package com.sleepycat.je.recovery;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.logging.Level;
import com.sleepycat.je.CheckpointConfig;
import com.sleepycat.je.DatabaseException;
import com.sleepycat.je.DbInternal;
import com.sleepycat.je.cleaner.Cleaner;
import com.sleepycat.je.cleaner.TrackedFileSummary;
import com.sleepycat.je.cleaner.UtilizationProfile;
import com.sleepycat.je.config.EnvironmentParams;
import com.sleepycat.je.dbi.DatabaseImpl;
import com.sleepycat.je.dbi.DbConfigManager;
import com.sleepycat.je.dbi.DbTree;
import com.sleepycat.je.dbi.EnvironmentImpl;
import com.sleepycat.je.dbi.INList;
import com.sleepycat.je.dbi.MemoryBudget;
import com.sleepycat.je.log.LogManager;
import com.sleepycat.je.tree.BIN;
import com.sleepycat.je.tree.IN;
import com.sleepycat.je.tree.Node;
import com.sleepycat.je.tree.SearchResult;
import com.sleepycat.je.tree.Tree;
import com.sleepycat.je.utilint.DaemonThread;
import com.sleepycat.je.utilint.DbLsn;
import com.sleepycat.je.utilint.PropUtil;
import com.sleepycat.je.utilint.Tracer;
import de.ovgu.cide.jakutil.*;
import com.sleepycat.je.EnvironmentStats;
import com.sleepycat.je.StatsConfig;

public class Checkpointer extends DaemonThread {

    private EnvironmentImpl envImpl;

    private LogManager logManager;

    private long checkpointId;

    private long logFileMax;

    private long lastCheckpointMillis;

    private long lastFirstActiveLsn;

    private long lastCheckpointEnd;

    private volatile int highestFlushLevel;

    public Checkpointer(EnvironmentImpl envImpl, long waitTime, String name) throws DatabaseException {
        super.init(0 + waitTime, name, envImpl);
        this.envImpl = envImpl;
        logSizeBytesInterval = envImpl.getConfigManager().getLong(EnvironmentParams.CHECKPOINTER_BYTES_INTERVAL);
        logFileMax = envImpl.getConfigManager().getLong(EnvironmentParams.LOG_FILE_MAX);
        nCheckpoints = 0;
        timeInterval = waitTime;
        lastCheckpointMillis = 0;
        highestFlushLevel = IN.MIN_LEVEL;
        logManager = envImpl.getLogManager();
    }

    public int getHighestFlushLevel() {
        return highestFlushLevel;
    }

    /**
     * Figure out the wakeup period. Supplied through this static method because
     * we need to pass wakeup period to the superclass and need to do the
     * calcuation outside this constructor.
     */
    public static long getWakeupPeriod(DbConfigManager configManager) throws IllegalArgumentException, DatabaseException {
        return new Checkpointer_getWakeupPeriod(configManager).execute();
    }

    /**
     * Set checkpoint id -- can only be done after recovery.
     */
    synchronized public void setCheckpointId(long lastCheckpointId) {
        checkpointId = lastCheckpointId;
    }

    /**
     * @return the first active LSN point of the last completed checkpoint. If
     * no checkpoint has run, return null.
     */
    public long getFirstActiveLsn() {
        return lastFirstActiveLsn;
    }

    /**
     * Initialize the FirstActiveLsn during recovery. The cleaner needs this.
     */
    public void setFirstActiveLsn(long lastFirstActiveLsn) {
        this.lastFirstActiveLsn = lastFirstActiveLsn;
    }

    /**
     * Determine whether a checkpoint should be run.
     * 1. If the force parameter is specified, always checkpoint.
     * 2. If the config object specifies time or log size, use that.
     * 3. If the environment is configured to use log size based checkpointing,
     * check the log.
     * 4. Lastly, use time based checking.
     */
    private boolean isRunnable(CheckpointConfig config) throws DatabaseException {
        return new Checkpointer_isRunnable(this, config).execute();
    }

    /**
     * The real work to do a checkpoint. This may be called by the checkpoint
     * thread when waking up, or it may be invoked programatically through the
     * api.
     * @param allowDeltasif true, this checkpoint may opt to log BIN deltas instead of
     * the full node.
     * @param flushAllif true, this checkpoint must flush all the way to the top of
     * the dbtree, instead of stopping at the highest level last
     * modified.
     * @param invokingSourcea debug aid, to indicate who invoked this checkpoint. (i.e.
     * recovery, the checkpointer daemon, the cleaner,
     * programatically)
     */
    public synchronized void doCheckpoint(CheckpointConfig config, boolean flushAll, String invokingSource) throws DatabaseException {
        new Checkpointer_doCheckpoint(this, config, flushAll, invokingSource).execute();
    }

    /**
     * Flush a FileSummaryLN node for each TrackedFileSummary that is currently
     * active. Tell the UtilizationProfile about the updated file summary.
     */
    private void flushUtilizationInfo() throws DatabaseException {
        if (!DbInternal.getCheckpointUP(envImpl.getConfigManager().getEnvironmentConfig())) {
            return;
        }
        UtilizationProfile profile = envImpl.getUtilizationProfile();
        TrackedFileSummary[] activeFiles = envImpl.getUtilizationTracker().getTrackedFiles();
        for (int i = 0; i < activeFiles.length; i += 1) {
            profile.flushFileSummary(activeFiles[i]);
        }
    }

    /**
     * Flush the nodes in order, from the lowest level to highest level. As a
     * flush dirties its parent, add it to the dirty map, thereby cascading the
     * writes up the tree. If flushAll wasn't specified, we need only cascade up
     * to the highest level set at the start of checkpointing.
     * Note that all but the top level INs and the BINDeltas are logged
     * provisionally. That's because we don't need to process lower INs because
     * the higher INs will end up pointing at them.
     */
    private void flushDirtyNodes(SortedMap dirtyMap, boolean flushAll, boolean allowDeltas, boolean flushExtraLevel, long checkpointStart) throws DatabaseException {
        while (dirtyMap.size() > 0) {
            Integer currentLevel = (Integer) dirtyMap.firstKey();
            boolean logProvisionally = (currentLevel.intValue() != highestFlushLevel);
            Set nodeSet = (Set) dirtyMap.get(currentLevel);
            Iterator iter = nodeSet.iterator();
            while (iter.hasNext()) {
                CheckpointReference targetRef = (CheckpointReference) iter.next();
                if (!(targetRef.db.isDeleted())) {
                    flushIN(targetRef, dirtyMap, currentLevel.intValue(), logProvisionally, allowDeltas, checkpointStart);
                }
                iter.remove();
            }
            dirtyMap.remove(currentLevel);
            if (currentLevel.intValue() == highestFlushLevel) {
                break;
            }
        }
    }

    /**
     * Scan the INList for all dirty INs. Arrange them in level sorted map for
     * level ordered flushing.
     */
    private SortedMap selectDirtyINs(boolean flushAll, boolean flushExtraLevel) throws DatabaseException {
        return new Checkpointer_selectDirtyINs(this, flushAll, flushExtraLevel).execute();
    }

    /**
     * Flush the target IN.
     */
    private void flushIN(CheckpointReference targetRef, Map dirtyMap, int currentLevel, boolean logProvisionally, boolean allowDeltas, long checkpointStart) throws DatabaseException {
        Tree tree = targetRef.db.getTree();
        boolean targetWasRoot = false;
        if (targetRef.isDbRoot) {
            RootFlusher flusher = new RootFlusher(targetRef.db, logManager, targetRef.nodeId);
            tree.withRootLatchedExclusive(flusher);
            boolean flushed = flusher.getFlushed();
            targetWasRoot = flusher.stillRoot();
            if (flushed) {
                DbTree dbTree = targetRef.db.getDbEnvironment().getDbMapTree();
                dbTree.modifyDbRoot(targetRef.db);
                nFullINFlushThisRun++;
                nFullINFlush++;
            }
        }
        if (!targetWasRoot) {
            SearchResult result = tree.getParentINForChildIN(targetRef.nodeId, targetRef.containsDuplicates, false, targetRef.mainTreeKey, targetRef.dupTreeKey, false, false, -1, null, false);
            if (result.parent != null) {
                boolean mustLogParent = false;
                try {
                    if (result.exactParentFound) {
                        IN renewedTarget = (IN) result.parent.getTarget(result.index);
                        if (renewedTarget == null) {
                            mustLogParent = true;
                        } else {
                            mustLogParent = logTargetAndUpdateParent(renewedTarget, result.parent, result.index, allowDeltas, checkpointStart, logProvisionally);
                        }
                    } else {
                        if (result.childNotResident) {
                            if (result.parent.getLevel() > currentLevel) {
                                mustLogParent = true;
                            }
                        }
                    }
                    if (mustLogParent) {
                        assert checkParentChildRelationship(result, currentLevel) : dumpParentChildInfo(result, result.parent, targetRef.nodeId, currentLevel, tree);
                        addToDirtyMap(dirtyMap, result.parent);
                    }
                } finally {
                    result.parent.releaseLatch();
                }
            }
        }
    }

    /**
     * @return true if this parent is appropriately 1 level above the child.
     */
    private boolean checkParentChildRelationship(SearchResult result, int childLevel) {
        if (result.childNotResident && !result.exactParentFound) {
            return true;
        }
        int parentLevel = result.parent.getLevel();
        boolean isMapTree = (childLevel & IN.DBMAP_LEVEL) != 0;
        boolean isMainTree = (childLevel & IN.MAIN_LEVEL) != 0;
        boolean checkOk = false;
        if (isMapTree || isMainTree) {
            if (parentLevel == (childLevel + 1)) {
                checkOk = true;
            }
        } else {
            if (childLevel == 1) {
                if (parentLevel == 2) {
                    checkOk = true;
                }
            } else {
                if ((parentLevel == IN.BIN_LEVEL) || (parentLevel == childLevel + 1)) {
                    checkOk = true;
                }
            }
        }
        return checkOk;
    }

    private String dumpParentChildInfo(SearchResult result, IN parent, long childNodeId, int currentLevel, Tree tree) throws DatabaseException {
        StringBuffer sb = new StringBuffer();
        sb.append("ckptId=").append(checkpointId);
        sb.append(" result=").append(result);
        sb.append(" parent node=").append(parent.getNodeId());
        sb.append(" level=").append(parent.getLevel());
        sb.append(" child node=").append(childNodeId);
        sb.append(" level=").append(currentLevel);
        return sb.toString();
    }

    private boolean logTargetAndUpdateParent(IN target, IN parent, int index, boolean allowDeltas, long checkpointStart, boolean logProvisionally) throws DatabaseException {
        target.latch(false);
        long newLsn = DbLsn.NULL_LSN;
        boolean mustLogParent = true;
        try {
            envImpl.lazyCompress(target);
            if (target.getDirty()) {
                newLsn = target.log(logManager, allowDeltas, logProvisionally, true, parent);
                if (allowDeltas && newLsn == DbLsn.NULL_LSN) {
                    nDeltaINFlushThisRun++;
                    nDeltaINFlush++;
                    long lastFullLsn = target.getLastFullVersion();
                    if (DbLsn.compareTo(lastFullLsn, checkpointStart) < 0) {
                        mustLogParent = false;
                    }
                }
            }
        } finally {
            target.releaseLatch();
        }
        if (newLsn != DbLsn.NULL_LSN) {
            nFullINFlushThisRun++;
            nFullINFlush++;
            if (target instanceof BIN) {
                nFullBINFlush++;
            }
            parent.updateEntry(index, newLsn);
        }
        return mustLogParent;
    }

    /**
     * Add a node to the dirty map. The dirty map is keyed by level (Integers)
     * and holds sets of IN references.
     */
    private void addToDirtyMap(Map dirtyMap, IN in) {
        Integer inLevel = new Integer(in.getLevel());
        Set inSet = (Set) dirtyMap.get(inLevel);
        if (inSet == null) {
            inSet = new HashSet();
            dirtyMap.put(inLevel, inSet);
        }
        inSet.add(new CheckpointReference(in.getDatabase(), in.getNodeId(), in.containsDuplicates(), in.isDbRoot(), in.getMainTreeKey(), in.getDupTreeKey()));
    }

    public static class CheckpointReference {

        DatabaseImpl db;

        long nodeId;

        boolean containsDuplicates;

        boolean isDbRoot;

        byte[] mainTreeKey;

        byte[] dupTreeKey;

        public CheckpointReference(DatabaseImpl db, long nodeId, boolean containsDuplicates, boolean isDbRoot, byte[] mainTreeKey, byte[] dupTreeKey) {
            this.db = db;
            this.nodeId = nodeId;
            this.containsDuplicates = containsDuplicates;
            this.isDbRoot = isDbRoot;
            this.mainTreeKey = mainTreeKey;
            this.dupTreeKey = dupTreeKey;
        }

        public boolean equals(Object o) {
            if (!(o instanceof CheckpointReference)) {
                return false;
            }
            CheckpointReference other = (CheckpointReference) o;
            return nodeId == other.nodeId;
        }

        public int hashCode() {
            return (int) nodeId;
        }
    }

    @MethodObject
    static class Checkpointer_getWakeupPeriod {

        Checkpointer_getWakeupPeriod(DbConfigManager configManager) {
            this.configManager = configManager;
        }

        long execute() throws IllegalArgumentException, DatabaseException {
            wakeupPeriod = PropUtil.microsToMillis(configManager.getLong(EnvironmentParams.CHECKPOINTER_WAKEUP_INTERVAL));
            bytePeriod = configManager.getLong(EnvironmentParams.CHECKPOINTER_BYTES_INTERVAL);
            if ((wakeupPeriod == 0) && (bytePeriod == 0)) {
                throw new IllegalArgumentException(EnvironmentParams.CHECKPOINTER_BYTES_INTERVAL.getName() + " and " + EnvironmentParams.CHECKPOINTER_WAKEUP_INTERVAL.getName() + " cannot both be 0. ");
            }
            result = 0;
            if (bytePeriod == 0) {
                result += wakeupPeriod;
            }
            return result;
        }

        protected DbConfigManager configManager;

        protected long wakeupPeriod;

        protected long bytePeriod;

        protected int result;
    }

    @MethodObject
    static class Checkpointer_isRunnable {

        Checkpointer_isRunnable(Checkpointer _this, CheckpointConfig config) {
            this._this = _this;
            this.config = config;
        }

        boolean execute() throws DatabaseException {
            {
                useBytesInterval = 0;
                useTimeInterval = 0;
                nextLsn = DbLsn.NULL_LSN;
                try {
                    if (config.getForce()) {
                        return true;
                    } else {
                        if (config.getKBytes() != 0) {
                            useBytesInterval = config.getKBytes() << 10;
                        } else {
                            if (config.getMinutes() != 0) {
                                useTimeInterval = config.getMinutes() * 60 * 1000;
                            } else {
                                if (_this.logSizeBytesInterval != 0) {
                                    useBytesInterval = _this.logSizeBytesInterval;
                                } else {
                                    useTimeInterval = _this.timeInterval;
                                }
                            }
                        }
                    }
                    if (useBytesInterval != 0) {
                        nextLsn = _this.envImpl.getFileManager().getNextLsn();
                        if (DbLsn.getNoCleaningDistance(nextLsn, _this.lastCheckpointEnd, _this.logFileMax) >= useBytesInterval) {
                            return true;
                        } else {
                            return false;
                        }
                    } else {
                        if (useTimeInterval != 0) {
                            lastUsedLsn = _this.envImpl.getFileManager().getLastUsedLsn();
                            if (((System.currentTimeMillis() - _this.lastCheckpointMillis) >= useTimeInterval) && (DbLsn.compareTo(lastUsedLsn, _this.lastCheckpointEnd) != 0)) {
                                return true;
                            } else {
                                return false;
                            }
                        } else {
                            return false;
                        }
                    }
                } finally {
                    sb = new StringBuffer();
                    {
                        sb.append("size interval=").append(useBytesInterval);
                    }
                    if (nextLsn != DbLsn.NULL_LSN) {
                        sb.append(" " + "nextLsn=").append(DbLsn.getNoFormatString(nextLsn));
                    }
                    if (_this.lastCheckpointEnd != DbLsn.NULL_LSN) {
                        sb.append(" lastCkpt=");
                        sb.append(DbLsn.getNoFormatString(_this.lastCheckpointEnd));
                    }
                    {
                        sb.append(" time interval=").append(useTimeInterval);
                    }
                    sb.append(" force=").append(config.getForce());
                    Tracer.trace(Level.FINEST, _this.envImpl, sb.toString());
                }
            }
        }

        protected Checkpointer _this;

        protected CheckpointConfig config;

        protected long useBytesInterval;

        protected long useTimeInterval;

        protected long nextLsn;

        protected long lastUsedLsn;

        protected StringBuffer sb;
    }

    @MethodObject
    static class Checkpointer_doCheckpoint {

        Checkpointer_doCheckpoint(Checkpointer _this, CheckpointConfig config, boolean flushAll, String invokingSource) {
            this._this = _this;
            this.config = config;
            this.flushAll = flushAll;
            this.invokingSource = invokingSource;
        }

        void execute() throws DatabaseException {
            if (_this.envImpl.isReadOnly()) {
                return;
            }
            if (!_this.isRunnable(config)) {
                return;
            }
            flushExtraLevel = false;
            cleaner = _this.envImpl.getCleaner();
            cleanerFiles = cleaner.getFilesAtCheckpointStart();
            if (cleanerFiles != null) {
                flushExtraLevel = true;
            }
            _this.lastCheckpointMillis = System.currentTimeMillis();
            _this.resetPerRunCounters();
            _this.checkpointId++;
            _this.nCheckpoints++;
            success = false;
            traced = false;
            dirtyMapMemSize = 0;
            mb = _this.envImpl.getMemoryBudget();
            try {
                checkpointStart = DbLsn.NULL_LSN;
                firstActiveLsn = DbLsn.NULL_LSN;
                dirtyMap = null;
                synchronized (_this.envImpl.getEvictor()) {
                    startEntry = new CheckpointStart(_this.checkpointId, invokingSource);
                    checkpointStart = _this.logManager.log(startEntry);
                    firstActiveLsn = _this.envImpl.getTxnManager().getFirstActiveLsn();
                    if (firstActiveLsn == DbLsn.NULL_LSN) {
                        firstActiveLsn = checkpointStart;
                    } else {
                        if (DbLsn.compareTo(checkpointStart, firstActiveLsn) < 0) {
                            firstActiveLsn = checkpointStart;
                        }
                    }
                    dirtyMap = _this.selectDirtyINs(flushAll, flushExtraLevel);
                }
                totalSize = 0;
                for (Iterator i = dirtyMap.values().iterator(); i.hasNext(); ) {
                    nodeSet = (Set) i.next();
                    size = nodeSet.size() * MemoryBudget.CHECKPOINT_REFERENCE_SIZE;
                    totalSize += size;
                    dirtyMapMemSize += size;
                }
                mb.updateMiscMemoryUsage(totalSize);
                allowDeltas = !config.getMinimizeRecoveryTime();
                _this.flushDirtyNodes(dirtyMap, flushAll, allowDeltas, flushExtraLevel, checkpointStart);
                _this.flushUtilizationInfo();
                endEntry = new CheckpointEnd(invokingSource, checkpointStart, _this.envImpl.getRootLsn(), firstActiveLsn, Node.getLastId(), _this.envImpl.getDbMapTree().getLastDbId(), _this.envImpl.getTxnManager().getLastTxnId(), _this.checkpointId);
                _this.trace(_this.envImpl, invokingSource, true);
                traced = true;
                _this.lastCheckpointEnd = _this.logManager.logForceFlush(endEntry, true);
                _this.lastFirstActiveLsn = firstActiveLsn;
                _this.lastCheckpointStart = checkpointStart;
                _this.highestFlushLevel = IN.MIN_LEVEL;
                success = true;
                if (cleanerFiles != null) {
                    cleaner.updateFilesAtCheckpointEnd(cleanerFiles);
                }
            } finally {
                mb.updateMiscMemoryUsage(0 - dirtyMapMemSize);
                if (!traced) {
                    _this.trace(_this.envImpl, invokingSource, success);
                }
            }
        }

        protected Checkpointer _this;

        protected CheckpointConfig config;

        protected boolean flushAll;

        protected String invokingSource;

        protected boolean flushExtraLevel;

        protected Cleaner cleaner;

        protected Set[] cleanerFiles;

        protected boolean success;

        protected boolean traced;

        protected int dirtyMapMemSize;

        protected MemoryBudget mb;

        protected long checkpointStart;

        protected long firstActiveLsn;

        protected SortedMap dirtyMap;

        protected CheckpointStart startEntry;

        protected int totalSize;

        protected Set nodeSet;

        protected int size;

        protected boolean allowDeltas;

        protected CheckpointEnd endEntry;
    }

    @MethodObject
    static class Checkpointer_selectDirtyINs {

        Checkpointer_selectDirtyINs(Checkpointer _this, boolean flushAll, boolean flushExtraLevel) {
            this._this = _this;
            this.flushAll = flushAll;
            this.flushExtraLevel = flushExtraLevel;
        }

        SortedMap execute() throws DatabaseException {
            newDirtyMap = new TreeMap();
            inMemINs = _this.envImpl.getInMemoryINs();
            inMemINs.latchMajor();
            totalSize = 0;
            mb = _this.envImpl.getMemoryBudget();
            try {
                iter = inMemINs.iterator();
                while (iter.hasNext()) {
                    in = (IN) iter.next();
                    in.latch(false);
                    try {
                        totalSize = mb.accumulateNewUsage(in, totalSize);
                        if (in.getDirty()) {
                            level = new Integer(in.getLevel());
                            {
                            }
                            if (newDirtyMap.containsKey(level)) {
                                dirtySet = (Set) newDirtyMap.get(level);
                            } else {
                                dirtySet = new HashSet();
                                newDirtyMap.put(level, dirtySet);
                            }
                            dirtySet.add(new CheckpointReference(in.getDatabase(), in.getNodeId(), in.containsDuplicates(), in.isDbRoot(), in.getMainTreeKey(), in.getDupTreeKey()));
                        }
                    } finally {
                        in.releaseLatch();
                    }
                }
                mb.refreshTreeMemoryUsage(totalSize);
                if (newDirtyMap.size() > 0) {
                    if (flushAll) {
                        _this.highestFlushLevel = _this.envImpl.getDbMapTree().getHighestLevel();
                    } else {
                        _this.highestFlushLevel = ((Integer) newDirtyMap.lastKey()).intValue();
                        if (flushExtraLevel) {
                            _this.highestFlushLevel += 1;
                        }
                    }
                } else {
                    _this.highestFlushLevel = IN.MAX_LEVEL;
                }
            } finally {
                inMemINs.releaseMajorLatchIfHeld();
            }
            return newDirtyMap;
        }

        protected Checkpointer _this;

        protected boolean flushAll;

        protected boolean flushExtraLevel;

        protected SortedMap newDirtyMap;

        protected INList inMemINs;

        protected long totalSize;

        protected MemoryBudget mb;

        protected Iterator iter;

        protected IN in;

        protected Integer level;

        protected Set dirtySet;
    }

    private long timeInterval;

    private long logSizeBytesInterval;

    public String toString() {
        StringBuffer sb = new StringBuffer();
        sb.append("<Checkpointer name=\"").append(name).append("\"/>");
        return sb.toString();
    }

    synchronized public void clearEnv() {
        envImpl = null;
    }

    /**
     * Return the number of retries when a deadlock exception occurs.
     */
    protected int nDeadlockRetries() throws DatabaseException {
        return envImpl.getConfigManager().getInt(EnvironmentParams.CHECKPOINTER_RETRY);
    }

    /**
     * Called whenever the DaemonThread wakes up from a sleep.
     */
    protected void onWakeup() throws DatabaseException {
        if (envImpl.isClosed()) {
            return;
        }
        doCheckpoint(CheckpointConfig.DEFAULT, false, "daemon");
    }

    private int nCheckpoints;

    private long lastCheckpointStart;

    private int nFullINFlush;

    private int nFullBINFlush;

    private int nDeltaINFlush;

    private int nFullINFlushThisRun;

    private int nDeltaINFlushThisRun;

    /**
     * Load stats.
     */
    public void loadStats(StatsConfig config, EnvironmentStats stat) throws DatabaseException {
        stat.setNCheckpoints(nCheckpoints);
        stat.setLastCheckpointStart(lastCheckpointStart);
        stat.setLastCheckpointEnd(lastCheckpointEnd);
        stat.setLastCheckpointId(checkpointId);
        stat.setNFullINFlush(nFullINFlush);
        stat.setNFullBINFlush(nFullBINFlush);
        stat.setNDeltaINFlush(nDeltaINFlush);
        if (config.getClear()) {
            nCheckpoints = 0;
            nFullINFlush = 0;
            nFullBINFlush = 0;
            nDeltaINFlush = 0;
        }
    }

    /**
     * Reset per-run counters.
     */
    private void resetPerRunCounters() {
        nFullINFlushThisRun = 0;
        nDeltaINFlushThisRun = 0;
    }

    private void trace(EnvironmentImpl envImpl, String invokingSource, boolean success) {
        StringBuffer sb = new StringBuffer();
        sb.append("Checkpoint ").append(checkpointId);
        sb.append(": source=").append(invokingSource);
        sb.append(" success=").append(success);
        sb.append(" nFullINFlushThisRun=").append(nFullINFlushThisRun);
        sb.append(" nDeltaINFlushThisRun=").append(nDeltaINFlushThisRun);
        Tracer.trace(Level.CONFIG, envImpl, sb.toString());
    }
}
