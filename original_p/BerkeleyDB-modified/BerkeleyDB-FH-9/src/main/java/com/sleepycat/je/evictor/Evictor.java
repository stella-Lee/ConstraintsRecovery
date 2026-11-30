package com.sleepycat.je.evictor;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import com.sleepycat.je.DatabaseException;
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
import com.sleepycat.je.utilint.TestHook;
import com.sleepycat.je.utilint.Tracer;
import de.ovgu.cide.jakutil.*;
import com.sleepycat.je.EnvironmentStats;
import com.sleepycat.je.StatsConfig;
import com.sleepycat.je.latch.LatchSupport;

public class Evictor extends DaemonThread {

    public static final String SOURCE_DAEMON = "daemon";

    public static final String SOURCE_MANUAL = "manual";

    public static final String SOURCE_CRITICAL = "critical";

    private static final boolean DEBUG = false;

    private EnvironmentImpl envImpl;

    private LogManager logManager;

    private volatile boolean active;

    private IN nextNode;

    private long currentRequiredEvictBytes;

    private int nodesPerScan;

    private long evictBytesSetting;

    private boolean evictByLruOnly;

    private NumberFormat formatter;

    private int nNodesScannedThisRun;

    EvictProfile evictProfile;

    private TestHook runnableHook;

    public Evictor(EnvironmentImpl envImpl, String name) throws DatabaseException {
        super(0, name, envImpl);
        this.envImpl = envImpl;
        logManager = envImpl.getLogManager();
        nextNode = null;
        DbConfigManager configManager = envImpl.getConfigManager();
        nodesPerScan = configManager.getInt(EnvironmentParams.EVICTOR_NODES_PER_SCAN);
        evictBytesSetting = configManager.getLong(EnvironmentParams.EVICTOR_EVICT_BYTES);
        evictByLruOnly = configManager.getBoolean(EnvironmentParams.EVICTOR_LRU_ONLY);
        detailedTraceLevel = Tracer.parseLevel(envImpl, EnvironmentParams.JE_LOGGING_LEVEL_EVICTOR);
        evictProfile = new EvictProfile();
        formatter = NumberFormat.getNumberInstance();
        active = false;
    }

    public String toString() {
        StringBuffer sb = new StringBuffer();
        sb.append("<Evictor name=\"").append(name).append("\"/>");
        return sb.toString();
    }

    synchronized public void clearEnv() {
        envImpl = null;
    }

    /**
     * Wakeup the evictor only if it's not already active.
     */
    public void alert() {
        if (!active) {
            wakeup();
        }
    }

    /**
     * May be called by the evictor thread on wakeup or programatically.
     */
    public void doEvict(String source) throws DatabaseException {
        doEvict(source, false);
    }

    /**
     * Allows performing eviction during shutdown, which is needed when during
     * checkpointing and cleaner log file deletion.
     */
    private synchronized void doEvict(String source, boolean evictDuringShutdown) throws DatabaseException {
        if (active) {
            return;
        }
        active = true;
        try {
            boolean progress = true;
            while (progress && (evictDuringShutdown || !isShutdownRequested()) && isRunnable(source)) {
                if (evictBatch(source, currentRequiredEvictBytes) == 0) {
                    progress = false;
                }
            }
        } finally {
            active = false;
        }
    }

    /**
     * Each iteration will latch and unlatch the major INList, and will attempt
     * to evict requiredEvictBytes, but will give up after a complete pass over
     * the major INList. Releasing the latch is important because it provides an
     * opportunity for to add the minor INList to the major INList.
     * @return the number of bytes evicted, or zero if no progress was made.
     */
    long evictBatch(String source, long requiredEvictBytes) throws DatabaseException {
        return new Evictor_evictBatch(this, source, requiredEvictBytes).execute();
    }

    /**
     * Return true if eviction should happen.
     */
    boolean isRunnable(String source) throws DatabaseException {
        return new Evictor_isRunnable(this, source).execute();
    }

    /**
     * Select a single node to evict.
     */
    private IN selectIN(INList inList, ScanIterator scanIter) throws DatabaseException {
        IN target = null;
        long targetGeneration = Long.MAX_VALUE;
        int targetLevel = Integer.MAX_VALUE;
        boolean targetDirty = true;
        boolean envIsReadOnly = envImpl.isReadOnly();
        int scanned = 0;
        boolean wrapped = false;
        while (scanned < nodesPerScan) {
            if (scanIter.hasNext()) {
                IN in = scanIter.next();
                nNodesScannedThisRun++;
                DatabaseImpl db = in.getDatabase();
                boolean b = db == null;
                b = b;
                if (b) {
                    String inInfo = " IN type=" + in.getLogType() + " id=" + in.getNodeId() + " not expected on INList";
                    String errMsg = (db == null) ? inInfo : "Database " + db.getDebugName() + " id=" + db.getId() + inInfo;
                    throw new DatabaseException(errMsg);
                }
                boolean b2 = false;
                b2 = b2;
                if (b2) {
                    continue;
                }
                if (db.getId().equals(DbTree.ID_DB_ID)) {
                    continue;
                }
                if (envIsReadOnly && (target != null) && in.getDirty()) {
                    continue;
                }
                int evictType = in.getEvictionType();
                if (evictType == IN.MAY_NOT_EVICT) {
                    continue;
                }
                if (evictByLruOnly) {
                    if (targetGeneration > in.getGeneration()) {
                        targetGeneration = in.getGeneration();
                        target = in;
                    }
                } else {
                    int level = normalizeLevel(in, evictType);
                    if (targetLevel != level) {
                        if (targetLevel > level) {
                            targetLevel = level;
                            targetDirty = in.getDirty();
                            targetGeneration = in.getGeneration();
                            target = in;
                        }
                    } else if (targetDirty != in.getDirty()) {
                        if (targetDirty) {
                            targetDirty = false;
                            targetGeneration = in.getGeneration();
                            target = in;
                        }
                    } else {
                        if (targetGeneration > in.getGeneration()) {
                            targetGeneration = in.getGeneration();
                            target = in;
                        }
                    }
                }
                scanned++;
            } else {
                if (wrapped) {
                    break;
                } else {
                    nextNode = inList.first();
                    scanIter.reset(nextNode);
                    wrapped = true;
                }
            }
        }
        if (target != null) {
            nNodesSelectedThisRun++;
            nNodesSelected++;
        }
        return target;
    }

    /**
     * Normalize the tree level of the given IN.
     * Is public for unit testing.
     * A BIN containing evictable LNs is given level 0, so it will be stripped
     * first. For non-duplicate and DBMAP trees, the high order bits are cleared
     * to make their levels correspond; that way, all bottom level nodes (BINs
     * and DBINs) are given the same eviction priority.
     * Note that BINs in a duplicate tree are assigned the same level as BINs in
     * a non-duplicate tree. This isn't always optimimal, but is the best we can
     * do considering that BINs in duplicate trees may contain a mix of LNs and
     * DINs.
     */
    public int normalizeLevel(IN in, int evictType) {
        int level = in.getLevel() & IN.LEVEL_MASK;
        if (level == 1 && evictType == IN.MAY_EVICT_LNS) {
            level = 0;
        }
        return level;
    }

    /**
     * Strip or evict this node.
     * @return number of bytes evicted.
     */
    private long evict(INList inList, IN target, ScanIterator scanIter) throws DatabaseException {
        boolean envIsReadOnly = envImpl.isReadOnly();
        long evictedBytes = 0;
        if (target.latchNoWait(false)) {
            try {
                if (target instanceof BIN) {
                    evictedBytes = ((BIN) target).evictLNs();
                    if (evictedBytes > 0) {
                        nBINsStrippedThisRun++;
                        nBINsStripped++;
                    }
                }
                if (evictedBytes == 0 && target.isEvictable()) {
                    Tree tree = target.getDatabase().getTree();
                    SearchResult result = tree.getParentINForChildIN(target, true, false);
                    if (result.exactParentFound) {
                        evictedBytes = evictIN(target, result.parent, result.index, inList, scanIter, envIsReadOnly);
                    }
                }
                evictedBytes = evictedBytes;
            } finally {
                target.releaseLatchIfOwner();
            }
            evictedBytes = evictedBytes;
        }
        return evictedBytes;
    }

    /**
     * Evict an IN. Dirty nodes are logged before they're evicted. inlist is
     * latched with the major latch by the caller.
     */
    private long evictIN(IN child, IN parent, int index, INList inlist, ScanIterator scanIter, boolean envIsReadOnly) throws DatabaseException {
        long evictBytes = 0;
        try {
            assert parent.isLatchOwner();
            long oldGenerationCount = child.getGeneration();
            IN renewedChild = (IN) parent.getTarget(index);
            if ((renewedChild != null) && (renewedChild.getGeneration() <= oldGenerationCount) && renewedChild.latchNoWait(false)) {
                try {
                    if (renewedChild.isEvictable()) {
                        long renewedChildLsn = DbLsn.NULL_LSN;
                        boolean newChildLsn = false;
                        if (renewedChild.getDirty()) {
                            if (!envIsReadOnly) {
                                boolean logProvisional = (envImpl.getCheckpointer() != null && (renewedChild.getLevel() < envImpl.getCheckpointer().getHighestFlushLevel()));
                                renewedChildLsn = renewedChild.log(logManager, false, logProvisional, true, parent);
                                newChildLsn = true;
                            }
                        } else {
                            renewedChildLsn = parent.getLsn(index);
                        }
                        if (renewedChildLsn != DbLsn.NULL_LSN) {
                            scanIter.mark();
                            inlist.removeLatchAlreadyHeld(renewedChild);
                            scanIter.resetToMark();
                            evictBytes = renewedChild.getInMemorySize();
                            evictBytes = evictBytes;
                            if (newChildLsn) {
                                parent.updateEntry(index, null, renewedChildLsn);
                            } else {
                                parent.updateEntry(index, (Node) null);
                            }
                            nNodesEvictedThisRun++;
                            nNodesEvicted++;
                        }
                    }
                    evictBytes = evictBytes;
                } finally {
                    renewedChild.releaseLatch();
                }
                evictBytes = evictBytes;
            }
            evictBytes = evictBytes;
        } finally {
            parent.releaseLatch();
        }
        evictBytes = evictBytes;
        return evictBytes;
    }

    /**
     * Used by unit tests.
     */
    IN getNextNode() {
        return nextNode;
    }

    public void setRunnableHook(TestHook hook) {
        runnableHook = hook;
    }

    static public class EvictProfile {

        private List candidates = new ArrayList();

        public boolean count(IN target) {
            candidates.add(new Long(target.getNodeId()));
            return true;
        }

        public List getCandidates() {
            return candidates;
        }

        public boolean clear() {
            candidates.clear();
            return true;
        }
    }

    private static class ScanIterator {

        private INList inList;

        private Iterator iter;

        private IN nextMark;

        ScanIterator(IN startingIN, INList inList) throws DatabaseException {
            this.inList = inList;
            reset(startingIN);
        }

        void reset(IN startingIN) throws DatabaseException {
            iter = inList.tailSet(startingIN).iterator();
        }

        IN mark() throws DatabaseException {
            if (iter.hasNext()) {
                nextMark = (IN) iter.next();
            } else {
                nextMark = (IN) inList.first();
            }
            return (IN) nextMark;
        }

        void resetToMark() throws DatabaseException {
            reset(nextMark);
        }

        boolean hasNext() {
            return iter.hasNext();
        }

        IN next() {
            return (IN) iter.next();
        }

        void remove() {
            iter.remove();
        }
    }

    @MethodObject
    static class Evictor_evictBatch {

        Evictor_evictBatch(Evictor _this, String source, long requiredEvictBytes) {
            this._this = _this;
            this.source = source;
            this.requiredEvictBytes = requiredEvictBytes;
        }

        long execute() throws DatabaseException {
            long result;
            _this.nNodesSelectedThisRun = 0;
            _this.nNodesEvictedThisRun = 0;
            _this.nNodesScannedThisRun = 0;
            _this.nBINsStrippedThisRun = 0;
            _this.nEvictPasses++;
            assert _this.evictProfile.clear();
            nBatchSets = 0;
            finished = false;
            evictBytes = 0;
            evictBytes += _this.envImpl.getUtilizationTracker().evictMemory();
            inList = _this.envImpl.getInMemoryINs();
            inList.latchMajor();
            inListStartSize = inList.getSize();
            try {
                if (inListStartSize == 0) {
                    _this.nextNode = null;
                    return 0;
                } else {
                    if (_this.nextNode == null) {
                        _this.nextNode = inList.first();
                    }
                }
                scanIter = new ScanIterator(_this.nextNode, inList);
                while ((evictBytes < requiredEvictBytes) && (_this.nNodesScannedThisRun <= inListStartSize)) {
                    target = _this.selectIN(inList, scanIter);
                    if (target == null) {
                        break;
                    } else {
                        assert _this.evictProfile.count(target);
                        evictBytes += _this.evict(inList, target, scanIter);
                    }
                    nBatchSets++;
                }
                _this.nextNode = scanIter.mark();
                finished = true;
            } finally {
                _this.nNodesScanned += _this.nNodesScannedThisRun;
                inList.releaseMajorLatch();
                logger = _this.envImpl.getLogger();
                if (logger.isLoggable(_this.detailedTraceLevel)) {
                    msg = "Evictor: ";
                    msg += "pass=" + _this.nEvictPasses;
                    msg += " finished=" + finished + " source=" + source + " requiredEvictBytes=" + _this.formatter.format(requiredEvictBytes) + " evictBytes=" + _this.formatter.format(evictBytes) + " inListSize=" + inListStartSize + " nNodesScanned=" + _this.nNodesScannedThisRun;
                    msg += " nNodesSelected=" + _this.nNodesSelectedThisRun + " nEvicted=" + _this.nNodesEvictedThisRun + " nBINsStripped=" + _this.nBINsStrippedThisRun;
                    msg += " nBatchSets=" + nBatchSets;
                    Tracer.trace(_this.detailedTraceLevel, _this.envImpl, msg);
                }
            }
            result = evictBytes;
            assert LatchSupport.countLatchesHeld() == 0 : "latches held = " + LatchSupport.countLatchesHeld();
            return result;
        }

        protected Evictor _this;

        protected String source;

        protected long requiredEvictBytes;

        protected int nBatchSets;

        protected boolean finished;

        protected long evictBytes;

        protected INList inList;

        protected int inListStartSize;

        protected ScanIterator scanIter;

        protected IN target;

        protected Logger logger;

        protected String msg;
    }

    @MethodObject
    static class Evictor_isRunnable {

        Evictor_isRunnable(Evictor _this, String source) {
            this._this = _this;
            this.source = source;
        }

        boolean execute() throws DatabaseException {
            boolean result;
            mb = _this.envImpl.getMemoryBudget();
            currentUsage = mb.getCacheMemoryUsage();
            maxMem = mb.getCacheBudget();
            doRun = ((currentUsage - maxMem) > 0);
            if (doRun) {
                _this.currentRequiredEvictBytes = _this.evictBytesSetting;
                _this.currentRequiredEvictBytes += (currentUsage - maxMem);
                if (_this.DEBUG) {
                    if (source == _this.SOURCE_CRITICAL) {
                        System.out.println("executed: critical runnable");
                    }
                }
            }
            if (_this.runnableHook != null) {
                doRun = ((Boolean) _this.runnableHook.getHookValue()).booleanValue();
                _this.currentRequiredEvictBytes = maxMem;
            }
            logger = _this.envImpl.getLogger();
            if (logger.isLoggable(_this.detailedTraceLevel)) {
                r = Runtime.getRuntime();
                totalBytes = r.totalMemory();
                freeBytes = r.freeMemory();
                usedBytes = r.totalMemory() - r.freeMemory();
                sb = new StringBuffer();
                sb.append(" source=").append(source);
                sb.append(" doRun=").append(doRun);
                sb.append(" JEusedBytes=").append(_this.formatter.format(currentUsage));
                sb.append(" requiredEvict=").append(_this.formatter.format(_this.currentRequiredEvictBytes));
                sb.append(" JVMtotalBytes= ").append(_this.formatter.format(totalBytes));
                sb.append(" JVMfreeBytes= ").append(_this.formatter.format(freeBytes));
                sb.append(" JVMusedBytes= ").append(_this.formatter.format(usedBytes));
                logger.log(_this.detailedTraceLevel, sb.toString());
            }
            result = false;
            result = result;
            result = doRun;
            return result;
        }

        protected Evictor _this;

        protected String source;

        protected MemoryBudget mb;

        protected long currentUsage;

        protected long maxMem;

        protected boolean doRun;

        protected Logger logger;

        protected Runtime r;

        protected long totalBytes;

        protected long freeBytes;

        protected long usedBytes;

        protected StringBuffer sb;

        protected boolean result;
    }

    private int nEvictPasses = 0;

    private long nNodesSelected = 0;

    private long nNodesSelectedThisRun;

    private int nNodesScanned = 0;

    private long nNodesEvicted = 0;

    private long nNodesEvictedThisRun;

    private long nBINsStripped = 0;

    private long nBINsStrippedThisRun;

    /**
     * Load stats.
     */
    public void loadStats(StatsConfig config, EnvironmentStats stat) throws DatabaseException {
        stat.setNEvictPasses(nEvictPasses);
        stat.setNNodesSelected(nNodesSelected);
        stat.setNNodesScanned(nNodesScanned);
        stat.setNNodesExplicitlyEvicted(nNodesEvicted);
        stat.setNBINsStripped(nBINsStripped);
        stat.setRequiredEvictBytes(currentRequiredEvictBytes);
        if (config.getClear()) {
            nEvictPasses = 0;
            nNodesSelected = 0;
            nNodesScanned = 0;
            nNodesEvicted = 0;
            nBINsStripped = 0;
        }
    }

    private Level detailedTraceLevel;

    protected void onWakeup() throws DatabaseException {
        doEvict(SOURCE_DAEMON);
    }
}
