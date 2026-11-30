package com.sleepycat.je.dbi;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.logging.ConsoleHandler;
import java.util.logging.FileHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import com.sleepycat.je.CheckpointConfig;
import com.sleepycat.je.Database;
import com.sleepycat.je.DatabaseConfig;
import com.sleepycat.je.DatabaseException;
import com.sleepycat.je.DbInternal;
import com.sleepycat.je.EnvironmentConfig;
import com.sleepycat.je.EnvironmentMutableConfig;
import com.sleepycat.je.LockStats;
import com.sleepycat.je.RunRecoveryException;
import com.sleepycat.je.Transaction;
import com.sleepycat.je.TransactionConfig;
import com.sleepycat.je.cleaner.Cleaner;
import com.sleepycat.je.cleaner.UtilizationProfile;
import com.sleepycat.je.cleaner.UtilizationTracker;
import com.sleepycat.je.config.EnvironmentParams;
import com.sleepycat.je.log.FileManager;
import com.sleepycat.je.log.LogManager;
import com.sleepycat.je.log.SyncedLogManager;
import com.sleepycat.je.recovery.Checkpointer;
import com.sleepycat.je.recovery.RecoveryInfo;
import com.sleepycat.je.recovery.RecoveryManager;
import com.sleepycat.je.tree.BIN;
import com.sleepycat.je.tree.BINReference;
import com.sleepycat.je.tree.IN;
import com.sleepycat.je.tree.Key;
import com.sleepycat.je.txn.Locker;
import com.sleepycat.je.txn.Txn;
import com.sleepycat.je.txn.TxnManager;
import com.sleepycat.je.utilint.DbLsn;
import com.sleepycat.je.utilint.PropUtil;
import com.sleepycat.je.utilint.Tracer;
import de.ovgu.cide.jakutil.*;
import com.sleepycat.je.log.TraceLogHandler;
import com.sleepycat.je.evictor.Evictor;
import com.sleepycat.je.incomp.INCompressor;
import com.sleepycat.je.VerifyConfig;
import com.sleepycat.je.EnvironmentStats;
import com.sleepycat.je.StatsConfig;
import com.sleepycat.je.TransactionStats;
import com.sleepycat.je.latch.Latch;
import com.sleepycat.je.latch.LatchSupport;
import com.sleepycat.je.latch.SharedLatch;
import com.sleepycat.je.log.LatchedLogManager;

public class EnvironmentImpl implements EnvConfigObserver {

    private static final boolean TEST_NO_LOCKING_MODE = false;

    private DbEnvState envState;

    private boolean closing;

    private File envHome;

    private int referenceCount;

    private boolean isTransactional;

    private boolean isNoLocking;

    private boolean isReadOnly;

    private MemoryBudget memoryBudget;

    private long lockTimeout;

    private long txnTimeout;

    private DbTree dbMapTree;

    private long mapTreeRootLsn = DbLsn.NULL_LSN;

    private INList inMemoryINs;

    private DbConfigManager configManager;

    private List configObservers;

    protected LogManager logManager;

    private FileManager fileManager;

    private TxnManager txnManager;

    private Checkpointer checkpointer;

    private Cleaner cleaner;

    private RecoveryInfo lastRecoveryInfo;

    private RunRecoveryException savedInvalidatingException;

    private static boolean forcedYield = false;

    private static int threadLocalReferenceCount = 0;

    /**
     * DbPrintLog doesn't need btree and dup comparators to function properly
     * don't require any instantiations. This flag, if true, indicates that
     * we've been called from DbPrintLog.
     */
    private static boolean noComparators = false;

    public static final boolean JAVA5_AVAILABLE;

    private static final String DISABLE_JAVA_ADLER32 = "je.disable.java.adler32";

    static {
        boolean ret = false;
        if (System.getProperty(DISABLE_JAVA_ADLER32) == null) {
            String javaVersion = System.getProperty("java.version");
            if (javaVersion != null && !javaVersion.startsWith("1.4.")) {
                ret = true;
            }
        }
        JAVA5_AVAILABLE = ret;
    }

    /**
     * Create a database environment to represent the data in envHome. dbHome.
     * Properties from the je.properties file in that directory are used to
     * initialize the system wide property bag. Properties passed to this method
     * are used to influence the open itself.
     * @param envHomeabsolute path of the database environment home directory
     * @param envConfig
     * @throws DatabaseExceptionon all other failures
     */
    public EnvironmentImpl(File envHome, EnvironmentConfig envConfig) throws DatabaseException {
        try {
            this.envHome = envHome;
            envState = DbEnvState.INIT;
            mapTreeRootLatch = LatchSupport.makeLatch("MapTreeRoot", this);
            configManager = new DbConfigManager(envConfig);
            configObservers = new ArrayList();
            addConfigObserver(this);
            memoryBudget = new MemoryBudget(this, configManager);
            envLogger = initLogger(envHome);
            forcedYield = configManager.getBoolean(EnvironmentParams.ENV_FORCED_YIELD);
            isTransactional = configManager.getBoolean(EnvironmentParams.ENV_INIT_TXN);
            isNoLocking = !(configManager.getBoolean(EnvironmentParams.ENV_INIT_LOCKING));
            if (isTransactional && isNoLocking) {
                if (TEST_NO_LOCKING_MODE) {
                    isNoLocking = !isTransactional;
                } else {
                    throw new IllegalArgumentException("Can't set 'je.env.isNoLocking' and " + "'je.env.isTransactional';");
                }
            }
            fairLatches = configManager.getBoolean(EnvironmentParams.ENV_FAIR_LATCHES);
            isReadOnly = configManager.getBoolean(EnvironmentParams.ENV_RDONLY);
            fileManager = new FileManager(this, envHome, isReadOnly);
            if (!envConfig.getAllowCreate() && !fileManager.filesExist()) {
                throw new DatabaseException("Enviroment creation isn't allowed, " + " but there is no pre-existing " + " environment in " + envHome);
            }
            if (fairLatches) {
                logManager = new LatchedLogManager(this, isReadOnly);
            } else {
                logManager = new SyncedLogManager(this, isReadOnly);
            }
            inMemoryINs = new INList(this);
            txnManager = new TxnManager(this);
            createDaemons();
            dbMapTree = new DbTree(this);
            referenceCount = 0;
            triggerLatch = LatchSupport.makeSharedLatch("TriggerLatch", this);
            if (configManager.getBoolean(EnvironmentParams.ENV_RECOVERY)) {
                try {
                    RecoveryManager recoveryManager = new RecoveryManager(this);
                    lastRecoveryInfo = recoveryManager.recover(isReadOnly);
                } finally {
                    try {
                        logManager.flush();
                        fileManager.clear();
                    } catch (IOException e) {
                        throw new DatabaseException(e.getMessage());
                    }
                }
            } else {
                isReadOnly = true;
                noComparators = true;
            }
            runOrPauseDaemons(configManager);
            lockTimeout = PropUtil.microsToMillis(configManager.getLong(EnvironmentParams.LOCK_TIMEOUT));
            txnTimeout = PropUtil.microsToMillis(configManager.getLong(EnvironmentParams.TXN_TIMEOUT));
            memoryBudget.initCacheMemoryUsage();
            open();
        } catch (DatabaseException e) {
            if (fileManager != null) {
                try {
                    fileManager.close();
                } catch (IOException IOE) {
                }
            }
            throw e;
        }
    }

    /**
     * Respond to config updates.
     */
    public void envConfigUpdate(DbConfigManager mgr) throws DatabaseException {
        runOrPauseDaemons(mgr);
    }

    /**
     * Read configurations for daemons, instantiate.
     */
    private void createDaemons() throws DatabaseException {
        new EnvironmentImpl_createDaemons(this).execute();
    }

    /**
     * Run or pause daemons, depending on config properties.
     */
    private void runOrPauseDaemons(DbConfigManager mgr) throws DatabaseException {
        if (!isReadOnly) {
            inCompressor.runOrPause(mgr.getBoolean(EnvironmentParams.ENV_RUN_INCOMPRESSOR));
            checkpointer.runOrPause(mgr.getBoolean(EnvironmentParams.ENV_RUN_CHECKPOINTER));
        }
        evictor.runOrPause(mgr.getBoolean(EnvironmentParams.ENV_RUN_EVICTOR));
    }

    /**
     * Returns the UtilizationTracker.
     */
    public UtilizationTracker getUtilizationTracker() {
        return cleaner.getUtilizationTracker();
    }

    /**
     * Returns the UtilizationProfile.
     */
    public UtilizationProfile getUtilizationProfile() {
        return cleaner.getUtilizationProfile();
    }

    /**
     * Log the map tree root and save the LSN.
     */
    public void logMapTreeRoot() throws DatabaseException {
        mapTreeRootLatch.acquire();
        try {
            mapTreeRootLsn = logManager.log(dbMapTree);
        } finally {
            mapTreeRootLatch.release();
        }
    }

    /**
     * Force a rewrite of the map tree root if required.
     */
    public void rewriteMapTreeRoot(long cleanerTargetLsn) throws DatabaseException {
        mapTreeRootLatch.acquire();
        try {
            if (DbLsn.compareTo(cleanerTargetLsn, mapTreeRootLsn) == 0) {
                mapTreeRootLsn = logManager.log(dbMapTree);
            }
        } finally {
            mapTreeRootLatch.release();
        }
    }

    /**
     * @return the mapping tree root LSN.
     */
    public long getRootLsn() {
        return mapTreeRootLsn;
    }

    /**
     * Set the mapping tree from the log. Called during recovery.
     */
    public void readMapTreeFromLog(long rootLsn) throws DatabaseException {
        dbMapTree = (DbTree) logManager.get(rootLsn);
        dbMapTree.setEnvironmentImpl(this);
        mapTreeRootLatch.acquire();
        try {
            mapTreeRootLsn = rootLsn;
        } finally {
            mapTreeRootLatch.release();
        }
    }

    /**
     * Not much to do, mark state.
     */
    public void open() {
        envState = DbEnvState.OPEN;
    }

    /**
     * Invalidate the environment. Done when a fatal exception
     * (RunRecoveryException) is thrown.
     */
    public void invalidate(RunRecoveryException e) {
        savedInvalidatingException = e;
        envState = DbEnvState.INVALID;
        requestShutdownDaemons();
    }

    /**
     * @return true if environment is open.
     */
    public boolean isOpen() {
        return (envState == DbEnvState.OPEN);
    }

    /**
     * @return true if close has begun, although the state may still be open.
     */
    public boolean isClosing() {
        return closing;
    }

    public boolean isClosed() {
        return (envState == DbEnvState.CLOSED);
    }

    /**
     * When a RunRecoveryException occurs or the environment is closed, further
     * writing can cause log corruption.
     */
    public boolean mayNotWrite() {
        return (envState == DbEnvState.INVALID) || (envState == DbEnvState.CLOSED);
    }

    public void checkIfInvalid() throws RunRecoveryException {
        if (envState == DbEnvState.INVALID) {
            savedInvalidatingException.setAlreadyThrown();
            throw savedInvalidatingException;
        }
    }

    public void checkNotClosed() throws DatabaseException {
        if (envState == DbEnvState.CLOSED) {
            throw new DatabaseException("Attempt to use a Environment that has been closed.");
        }
    }

    public synchronized void close() throws DatabaseException {
        if (--referenceCount <= 0) {
            doClose(true);
        }
    }

    public synchronized void close(boolean doCheckpoint) throws DatabaseException {
        if (--referenceCount <= 0) {
            doClose(doCheckpoint);
        }
    }

    private void doClose(boolean doCheckpoint) throws DatabaseException {
        StringBuffer errors = new StringBuffer();
        try {
            {
                envState.checkState(DbEnvState.VALID_FOR_CLOSE, DbEnvState.CLOSED);
            }
            requestShutdownDaemons();
            if (doCheckpoint && !isReadOnly && (envState != DbEnvState.INVALID) && logManager.getLastLsnAtRecovery() != fileManager.getLastUsedLsn()) {
                CheckpointConfig ckptConfig = new CheckpointConfig();
                ckptConfig.setForce(true);
                ckptConfig.setMinimizeRecoveryTime(true);
                try {
                    invokeCheckpoint(ckptConfig, false, "close");
                } catch (DatabaseException IE) {
                    errors.append("\nException performing checkpoint: ");
                    errors.append(IE.toString()).append("\n");
                }
            }
            try {
                shutdownDaemons();
            } catch (InterruptedException IE) {
                errors.append("\nException shutting down daemon threads: ");
                errors.append(IE.toString()).append("\n");
            }
            try {
                logManager.flush();
            } catch (DatabaseException DBE) {
                errors.append("\nException flushing log manager: ");
                errors.append(DBE.toString()).append("\n");
            }
            try {
                fileManager.clear();
            } catch (IOException IOE) {
                errors.append("\nException clearing file manager: ");
                errors.append(IOE.toString()).append("\n");
            } catch (DatabaseException DBE) {
                errors.append("\nException clearing file manager: ");
                errors.append(DBE.toString()).append("\n");
            }
            try {
                fileManager.close();
            } catch (IOException IOE) {
                errors.append("\nException clearing file manager: ");
                errors.append(IOE.toString()).append("\n");
            } catch (DatabaseException DBE) {
                errors.append("\nException clearing file manager: ");
                errors.append(DBE.toString()).append("\n");
            }
            try {
                inMemoryINs.clear();
            } catch (DatabaseException DBE) {
                errors.append("\nException closing file manager: ");
                errors.append(DBE.toString()).append("\n");
            }
            closeLogger();
            DbEnvPool.getInstance().remove(envHome);
            try {
                checkLeaks();
                LatchSupport.clearNotes();
            } catch (DatabaseException DBE) {
                errors.append("\nException performing validity checks: ");
                errors.append(DBE.toString()).append("\n");
            }
        } finally {
            envState = DbEnvState.CLOSED;
        }
        if (errors.length() > 0 && savedInvalidatingException == null) {
            throw new RunRecoveryException(this, errors.toString());
        }
    }

    public synchronized void closeAfterRunRecovery() throws DatabaseException {
        try {
            shutdownDaemons();
        } catch (InterruptedException IE) {
        }
        try {
            fileManager.clear();
        } catch (Exception e) {
        }
        try {
            fileManager.close();
        } catch (Exception e) {
        }
        DbEnvPool.getInstance().remove(envHome);
    }

    public synchronized void forceClose() throws DatabaseException {
        referenceCount = 1;
        close();
    }

    public synchronized void incReferenceCount() {
        referenceCount++;
    }

    public static int getThreadLocalReferenceCount() {
        return threadLocalReferenceCount;
    }

    public static synchronized void incThreadLocalReferenceCount() {
        threadLocalReferenceCount++;
    }

    public static synchronized void decThreadLocalReferenceCount() {
        threadLocalReferenceCount--;
    }

    public static boolean getNoComparators() {
        return noComparators;
    }

    /**
     * Invoke a checkpoint programatically. Note that only one checkpoint may
     * run at a time.
     */
    public boolean invokeCheckpoint(CheckpointConfig config, boolean flushAll, String invokingSource) throws DatabaseException {
        if (checkpointer != null) {
            checkpointer.doCheckpoint(config, flushAll, invokingSource);
            return true;
        } else {
            return false;
        }
    }

    public int invokeCleaner() throws DatabaseException {
        if (cleaner != null) {
            return cleaner.doClean(true, false);
        } else {
            return 0;
        }
    }

    private void requestShutdownDaemons() {
        closing = true;
        if (inCompressor != null) {
            inCompressor.requestShutdown();
        }
        if (evictor != null) {
            evictor.requestShutdown();
        }
        if (checkpointer != null) {
            checkpointer.requestShutdown();
        }
    }

    /**
     * Ask all daemon threads to shut down.
     */
    private void shutdownDaemons() throws InterruptedException {
        shutdownINCompressor();
        shutdownCheckpointer();
        shutdownEvictor();
    }

    void shutdownCheckpointer() throws InterruptedException {
        if (checkpointer != null) {
            checkpointer.shutdown();
            checkpointer.clearEnv();
            checkpointer = null;
        }
        return;
    }

    public boolean isNoLocking() {
        return isNoLocking;
    }

    public boolean isTransactional() {
        return isTransactional;
    }

    public boolean isReadOnly() {
        return isReadOnly;
    }

    public DatabaseImpl createDb(Locker locker, String databaseName, DatabaseConfig dbConfig, Database databaseHandle) throws DatabaseException {
        return dbMapTree.createDb(locker, databaseName, dbConfig, databaseHandle);
    }

    /**
     * Get a database object given a database name.
     * @param databaseNametarget database.
     * @return null if database doesn't exist.
     */
    public DatabaseImpl getDb(Locker locker, String databaseName, Database databaseHandle) throws DatabaseException {
        return dbMapTree.getDb(locker, databaseName, databaseHandle);
    }

    public List getDbNames() throws DatabaseException {
        return dbMapTree.getDbNames();
    }

    /**
     * For debugging.
     */
    public void dumpMapTree() throws DatabaseException {
        dbMapTree.dump();
    }

    /**
     * Transactional services.
     */
    public Txn txnBegin(Transaction parent, TransactionConfig txnConfig) throws DatabaseException {
        if (!isTransactional) {
            throw new DatabaseException("beginTransaction called, " + " but Environment was not opened " + "with transactional cpabilities");
        }
        return txnManager.txnBegin(parent, txnConfig);
    }

    public LogManager getLogManager() {
        return logManager;
    }

    public FileManager getFileManager() {
        return fileManager;
    }

    public DbTree getDbMapTree() {
        return dbMapTree;
    }

    /**
     * Returns the config manager for the current base configuration.
     * <p>
     * The configuration can change, but changes are made by replacing the
     * config manager object with a enw one. To use a consistent set of
     * properties, call this method once and query the returned manager
     * repeatedly for each property, rather than getting the config manager via
     * this method for each property individually.
     * </p>
     */
    public DbConfigManager getConfigManager() {
        return configManager;
    }

    /**
     * Clones the current configuration.
     */
    public EnvironmentConfig cloneConfig() {
        return DbInternal.cloneConfig(configManager.getEnvironmentConfig());
    }

    /**
     * Clones the current mutable configuration.
     */
    public EnvironmentMutableConfig cloneMutableConfig() {
        return DbInternal.cloneMutableConfig(configManager.getEnvironmentConfig());
    }

    /**
     * Throws an exception if an immutable property is changed.
     */
    public void checkImmutablePropsForEquality(EnvironmentConfig config) throws IllegalArgumentException {
        DbInternal.checkImmutablePropsForEquality(configManager.getEnvironmentConfig(), config);
    }

    /**
     * Changes the mutable config properties that are present in the given
     * config, and notifies all config observer.
     */
    public synchronized void setMutableConfig(EnvironmentMutableConfig config) throws DatabaseException {
        EnvironmentConfig newConfig = DbInternal.cloneConfig(configManager.getEnvironmentConfig());
        DbInternal.copyMutablePropsTo(config, newConfig);
        configManager = new DbConfigManager(newConfig);
        for (int i = configObservers.size() - 1; i >= 0; i -= 1) {
            EnvConfigObserver o = (EnvConfigObserver) configObservers.get(i);
            o.envConfigUpdate(configManager);
        }
    }

    /**
     * Adds an observer of mutable config changes.
     */
    public synchronized void addConfigObserver(EnvConfigObserver o) {
        configObservers.add(o);
    }

    /**
     * Removes an observer of mutable config changes.
     */
    public synchronized void removeConfigObserver(EnvConfigObserver o) {
        configObservers.remove(o);
    }

    public INList getInMemoryINs() {
        return inMemoryINs;
    }

    public TxnManager getTxnManager() {
        return txnManager;
    }

    public Checkpointer getCheckpointer() {
        return checkpointer;
    }

    public Cleaner getCleaner() {
        return cleaner;
    }

    public MemoryBudget getMemoryBudget() {
        return memoryBudget;
    }

    /**
     * Info about the last recovery
     */
    public RecoveryInfo getLastRecoveryInfo() {
        return lastRecoveryInfo;
    }

    /**
     * Get the environment home directory.
     */
    public File getEnvironmentHome() {
        return envHome;
    }

    public long getTxnTimeout() {
        return txnTimeout;
    }

    public long getLockTimeout() {
        return lockTimeout;
    }

    /**
     * For stress testing. Should only ever be called from an assert.
     */
    public static boolean maybeForceYield() {
        if (forcedYield) {
            Thread.yield();
        }
        return true;
    }

    @MethodObject
    static class EnvironmentImpl_createDaemons {

        EnvironmentImpl_createDaemons(EnvironmentImpl _this) {
            this._this = _this;
        }

        void execute() throws DatabaseException {
            _this.evictor = new Evictor(_this, "Evictor");
            checkpointerWakeupTime = 0;
            checkpointerWakeupTime = Checkpointer.getWakeupPeriod(_this.configManager);
            _this.checkpointer = new Checkpointer(_this, checkpointerWakeupTime, "Checkpointer");
            compressorWakeupInterval = PropUtil.microsToMillis(_this.configManager.getLong(EnvironmentParams.COMPRESSOR_WAKEUP_INTERVAL));
            _this.inCompressor = new INCompressor(_this, compressorWakeupInterval, "INCompressor");
            _this.cleaner = new Cleaner(_this, "Cleaner");
        }

        protected EnvironmentImpl _this;

        protected long checkpointerWakeupTime;

        protected long compressorWakeupInterval;
    }

    private Logger envLogger;

    /**
     * Initialize the debugging logging system. Note that publishing to the
     * database log is not permitted until we've initialized the file manager in
     * recovery. We can't log safely before that.
     */
    private Logger initLogger(File envHome) throws DatabaseException {
        return new EnvironmentImpl_initLogger(this, envHome).execute();
    }

    /**
     * Close down the logger.
     */
    public void closeLogger() {
        Handler[] handlers = envLogger.getHandlers();
        for (int i = 0; i < handlers.length; i++) {
            handlers[i].close();
        }
    }

    /**
     * @return environment Logger, for use in debugging output.
     */
    public Logger getLogger() {
        return envLogger;
    }

    @MethodObject
    static class EnvironmentImpl_initLogger {

        EnvironmentImpl_initLogger(EnvironmentImpl _this, File envHome) {
            this._this = _this;
            this.envHome = envHome;
        }

        Logger execute() throws DatabaseException {
            logger = Logger.getAnonymousLogger();
            logger.setUseParentHandlers(false);
            level = Tracer.parseLevel(_this, EnvironmentParams.JE_LOGGING_LEVEL);
            logger.setLevel(level);
            return logger;
        }

        protected EnvironmentImpl _this;

        protected File envHome;

        protected Logger logger;

        protected Level level;
    }

    private Evictor evictor;

    public void invokeEvictor() throws DatabaseException {
        if (evictor != null) {
            evictor.doEvict(Evictor.SOURCE_MANUAL);
        }
    }

    public void shutdownEvictor() throws InterruptedException {
        if (evictor != null) {
            evictor.shutdown();
            evictor.clearEnv();
            evictor = null;
        }
        return;
    }

    public Evictor getEvictor() {
        return evictor;
    }

    void alertEvictor() {
        if (evictor != null) {
            evictor.alert();
        }
    }

    /**
     * Remove a database.
     */
    public void dbRemove(Locker locker, String databaseName) throws DatabaseException {
        dbMapTree.dbRemove(locker, databaseName);
    }

    private INCompressor inCompressor;

    /**
     * Return the incompressor. In general, don't use this directly because it's
     * easy to forget that the incompressor can be null at times (i.e during the
     * shutdown procedure. Instead, wrap the functionality within this class,
     * like lazyCompress.
     */
    public INCompressor getINCompressor() {
        return inCompressor;
    }

    /**
     * Tells the asynchronous IN compressor thread about a BIN with a deleted
     * entry.
     */
    public void addToCompressorQueue(BIN bin, Key deletedKey, boolean doWakeup) throws DatabaseException {
        if (inCompressor != null) {
            inCompressor.addBinKeyToQueue(bin, deletedKey, doWakeup);
        }
    }

    /**
     * Tells the asynchronous IN compressor thread about a BINReference with a
     * deleted entry.
     */
    public void addToCompressorQueue(BINReference binRef, boolean doWakeup) throws DatabaseException {
        if (inCompressor != null) {
            inCompressor.addBinRefToQueue(binRef, doWakeup);
        }
    }

    /**
     * Tells the asynchronous IN compressor thread about a collections of
     * BINReferences with deleted entries.
     */
    public void addToCompressorQueue(Collection binRefs, boolean doWakeup) throws DatabaseException {
        if (inCompressor != null) {
            inCompressor.addMultipleBinRefsToQueue(binRefs, doWakeup);
        }
    }

    /**
     * Do lazy compression at opportune moments.
     */
    public void lazyCompress(IN in) throws DatabaseException {
        if (inCompressor != null) {
            inCompressor.lazyCompress(in);
        }
    }

    /**
     * Invoke a compress programatically. Note that only one compress may run at
     * a time.
     */
    public boolean invokeCompressor() throws DatabaseException {
        if (inCompressor != null) {
            inCompressor.doCompress();
            return true;
        } else {
            return false;
        }
    }

    /**
     * Available for the unit tests.
     */
    public void shutdownINCompressor() throws InterruptedException {
        if (inCompressor != null) {
            inCompressor.shutdown();
            inCompressor.clearEnv();
            inCompressor = null;
        }
        return;
    }

    public int getINCompressorQueueSize() throws DatabaseException {
        return inCompressor.getBinRefQueueSize();
    }

    /**
     * Debugging support. Check for leaked locks and transactions.
     */
    private void checkLeaks() throws DatabaseException {
        new EnvironmentImpl_checkLeaks(this).execute();
    }

    @MethodObject
    static class EnvironmentImpl_checkLeaks {

        EnvironmentImpl_checkLeaks(EnvironmentImpl _this) {
            this._this = _this;
        }

        void execute() throws DatabaseException {
            if (!_this.configManager.getBoolean(EnvironmentParams.ENV_CHECK_LEAKS)) {
                return;
            }
            clean = true;
            statsConfig = new StatsConfig();
            statsConfig.setFast(false);
            lockStat = _this.lockStat(statsConfig);
            if (lockStat.getNTotalLocks() != 0) {
                clean = false;
                System.out.println("Problem: " + lockStat.getNTotalLocks() + " locks left");
                _this.txnManager.getLockManager().dump();
            }
            txnStat = _this.txnStat(statsConfig);
            if (txnStat.getNActive() != 0) {
                clean = false;
                System.out.println("Problem: " + txnStat.getNActive() + " txns left");
                active = txnStat.getActiveTxns();
                if (active != null) {
                    for (int i = 0; i < active.length; i += 1) {
                        System.out.println(active[i]);
                    }
                }
            }
            if (LatchSupport.countLatchesHeld() > 0) {
                clean = false;
                System.out.println("Some latches held at env close.");
                LatchSupport.dumpLatchesHeld();
            }
            assert clean : "Lock, transaction, or latch left behind at environment close";
        }

        protected EnvironmentImpl _this;

        protected boolean clean;

        protected StatsConfig statsConfig;

        protected LockStats lockStat;

        protected TransactionStats txnStat;

        protected TransactionStats.Active[] active;
    }

    /**
     * Retrieve and return stat information.
     */
    synchronized public EnvironmentStats loadStats(StatsConfig config) throws DatabaseException {
        EnvironmentStats stats = new EnvironmentStats();
        inCompressor.loadStats(config, stats);
        evictor.loadStats(config, stats);
        checkpointer.loadStats(config, stats);
        cleaner.loadStats(config, stats);
        logManager.loadStats(config, stats);
        memoryBudget.loadStats(config, stats);
        return stats;
    }

    /**
     * Retrieve lock statistics
     */
    synchronized public LockStats lockStat(StatsConfig config) throws DatabaseException {
        return txnManager.lockStat(config);
    }

    /**
     * Retrieve txn statistics
     */
    synchronized public TransactionStats txnStat(StatsConfig config) throws DatabaseException {
        return txnManager.txnStat(config);
    }

    private static boolean fairLatches;

    private Latch mapTreeRootLatch;

    private SharedLatch triggerLatch;

    public static boolean getFairLatches() {
        return fairLatches;
    }

    /**
     * Returns the shared trigger latch.
     */
    public SharedLatch getTriggerLatch() {
        return triggerLatch;
    }

    /**
     * Add the database log as one of the debug logging destinations when the
     * logging system is sufficiently initialized.
     */
    public void enableDebugLoggingToDbLog() throws DatabaseException {
        if (configManager.getBoolean(EnvironmentParams.JE_LOGGING_DBLOG)) {
            Handler dbLogHandler = new TraceLogHandler(this);
            Level level = Level.parse(configManager.get(EnvironmentParams.JE_LOGGING_LEVEL));
            dbLogHandler.setLevel(level);
            envLogger.addHandler(dbLogHandler);
        }
    }

    public void verifyCursors() throws DatabaseException {
        inCompressor.verifyCursors();
    }

    public boolean verify(VerifyConfig config, PrintStream out) throws DatabaseException {
        return dbMapTree.verify(config, out);
    }
}
