package com.sleepycat.je.utilint;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.logging.Level;
import com.sleepycat.je.DatabaseException;
import com.sleepycat.je.config.ConfigParam;
import com.sleepycat.je.dbi.EnvironmentImpl;
import com.sleepycat.je.log.LogEntryType;
import com.sleepycat.je.log.LogReadable;
import com.sleepycat.je.log.LogUtils;
import com.sleepycat.je.log.LoggableObject;
import de.ovgu.cide.jakutil.*;

public class Tracer implements LoggableObject, LogReadable {

    public static final String INFO_FILES = "je.info";

    private Timestamp time;

    private String msg;

    /**
     * Create a new debug record.
     */
    public Tracer(String msg) {
        this.time = getCurrentTimestamp();
        this.msg = msg;
    }

    /**
     * Logger method for recording a general message.
     */
    public static void trace(Level logLevel, EnvironmentImpl envImpl, String msg) {
        envImpl.getLogger().log(logLevel, msg);
    }

    /**
     * Parse a logging level config parameter, and return a more explanatory
     * error message if it doesn't parse.
     */
    public static Level parseLevel(EnvironmentImpl envImpl, ConfigParam configParam) throws DatabaseException {
        Level level = null;
        try {
            String levelVal = envImpl.getConfigManager().get(configParam);
            level = Level.parse(levelVal);
        } catch (IllegalArgumentException e) {
            throw new DatabaseException("Problem parsing parameter " + configParam.getName() + ": " + e.getMessage(), e);
        }
        return level;
    }

    /**
     * @return a timestamp for "now"
     */
    private Timestamp getCurrentTimestamp() {
        Calendar cal = Calendar.getInstance();
        return new Timestamp(cal.getTime().getTime());
    }

    /**
     * @return the stacktrace for an exception
     */
    public static String getStackTrace(Throwable t) {
        StringWriter s = new StringWriter();
        t.printStackTrace(new PrintWriter(s));
        String stackTrace = s.toString();
        stackTrace = stackTrace.replaceAll("<", "&lt;");
        stackTrace = stackTrace.replaceAll(">", "&gt;");
        return stackTrace;
    }

    /**
     * Create trace record that will be filled in from the log.
     */
    Tracer() {
    }

    public String getMessage() {
        return msg;
    }

    /**
     * Logger method for recording an exception and stacktrace.
     */
    public static void trace(EnvironmentImpl envImpl, String sourceClass, String sourceMethod, String msg, Throwable t) {
        envImpl.getLogger().logp(Level.SEVERE, sourceClass, sourceMethod, msg + "\n" + Tracer.getStackTrace(t));
    }

    public LogEntryType getLogType() {
        return LogEntryType.LOG_TRACE;
    }

    public int getLogSize() {
        return LogUtils.getTimestampLogSize() + LogUtils.getStringLogSize(msg);
    }

    public void writeToLog(ByteBuffer logBuffer) {
        LogUtils.writeTimestamp(logBuffer, time);
        LogUtils.writeString(logBuffer, msg);
    }

    public void readFromLog(ByteBuffer itemBuffer, byte entryTypeVersion) {
        time = LogUtils.readTimestamp(itemBuffer);
        msg = LogUtils.readString(itemBuffer);
    }

    public void dumpLog(StringBuffer sb, boolean verbose) {
        sb.append("<Dbg time=\"");
        sb.append(time);
        sb.append("\">");
        sb.append(msg);
        sb.append("</Dbg>");
    }

    public boolean logEntryIsTransactional() {
        return false;
    }

    public long getTransactionId() {
        return 0;
    }

    public void postLogWork(long justLoggedLsn) {
    }

    public boolean marshallOutsideWriteLatch() {
        return false;
    }

    public boolean countAsObsoleteWhenLogged() {
        return false;
    }
}
