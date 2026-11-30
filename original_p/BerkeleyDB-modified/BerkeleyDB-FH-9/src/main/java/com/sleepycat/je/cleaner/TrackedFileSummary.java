package com.sleepycat.je.cleaner;

import com.sleepycat.je.dbi.MemoryBudget;
import de.ovgu.cide.jakutil.*;

public class TrackedFileSummary extends FileSummary {

    private UtilizationTracker tracker;

    private long fileNum;

    private OffsetList obsoleteOffsets;

    private boolean trackDetail;

    private boolean allowFlush = true;

    /**
     * Creates an empty tracked summary.
     */
    TrackedFileSummary(UtilizationTracker tracker, long fileNum, boolean trackDetail) {
        this.tracker = tracker;
        this.fileNum = fileNum;
        this.trackDetail = trackDetail;
    }

    /**
     * Returns whether this summary is allowed or prohibited from being flushed
     * or evicted during cleaning.  By default, flushing is allowed.
     */
    public boolean getAllowFlush() {
        return allowFlush;
    }

    /**
     * Allows or prohibits this summary from being flushed or evicted during
     * cleaning.  By default, flushing is allowed.
     */
    void setAllowFlush(boolean allowFlush) {
        this.allowFlush = allowFlush;
    }

    /**
     * Returns the file number being tracked.
     */
    public long getFileNumber() {
        return fileNum;
    }

    /**
     * Overrides reset for a tracked file, and is called when a FileSummaryLN
     * is written to the log.
     * <p>Must be called under the log write latch.</p>
     */
    public void reset() {
        obsoleteOffsets = null;
        tracker.resetFile(this);
        if (memSize > 0) {
            updateMemoryBudget(0 - memSize);
        }
        super.reset();
    }

    /**
     * Tracks the given offset as obsolete or non-obsolete.
     * <p>Must be called under the log write latch.</p>
     */
    void trackObsolete(long offset) {
        new TrackedFileSummary_trackObsolete(this, offset).execute();
    }

    /**
     * Adds the obsolete offsets as well as the totals of the given object.
     */
    void addTrackedSummary(TrackedFileSummary other) {
        add(other);
        if (other.obsoleteOffsets != null) {
            if (obsoleteOffsets != null) {
                if (obsoleteOffsets.merge(other.obsoleteOffsets)) {
                    updateMemoryBudget(-MemoryBudget.TFS_LIST_SEGMENT_OVERHEAD);
                }
            } else {
                obsoleteOffsets = other.obsoleteOffsets;
            }
        }
    }

    /**
     * Returns obsolete offsets as an array of longs, or null if none.
     */
    public long[] getObsoleteOffsets() {
        if (obsoleteOffsets != null) {
            return obsoleteOffsets.toArray();
        } else {
            return null;
        }
    }

    /**
     * Returns whether the given offset is present in the tracked offsets.
     * This does not indicate whether the offset is obsolete in general, but
     * only if it is known to be obsolete in this version of the tracked
     * information.
     */
    boolean containsObsoleteOffset(long offset) {
        if (obsoleteOffsets != null) {
            return obsoleteOffsets.contains(offset);
        } else {
            return false;
        }
    }

    @MethodObject
    static class TrackedFileSummary_trackObsolete {

        TrackedFileSummary_trackObsolete(TrackedFileSummary _this, long offset) {
            this._this = _this;
            this.offset = offset;
        }

        void execute() {
            if (!_this.trackDetail) {
                return;
            }
            adjustMem = 0;
            if (_this.obsoleteOffsets == null) {
                _this.obsoleteOffsets = new OffsetList();
                adjustMem += MemoryBudget.TFS_LIST_INITIAL_OVERHEAD;
            }
            if (_this.obsoleteOffsets.add(offset, _this.tracker.getEnvironment().isOpen())) {
                adjustMem += MemoryBudget.TFS_LIST_SEGMENT_OVERHEAD;
            }
            if (adjustMem != 0) {
                _this.updateMemoryBudget(adjustMem);
            }
        }

        protected TrackedFileSummary _this;

        protected long offset;

        protected int adjustMem;
    }

    private int memSize;

    /**
     * Return the total memory size for this object.  We only bother to budget
     * obsolete detail, not the overhead for this object, for two reasons:
     * 1) The number of these objects is very small, and 2) unit tests disable
     * detail tracking as a way to prevent budget adjustments here.
     */
    int getMemorySize() {
        return memSize;
    }

    private void updateMemoryBudget(int delta) {
        memSize += delta;
        tracker.getEnvironment().getMemoryBudget().updateMiscMemoryUsage(delta);
    }
}
