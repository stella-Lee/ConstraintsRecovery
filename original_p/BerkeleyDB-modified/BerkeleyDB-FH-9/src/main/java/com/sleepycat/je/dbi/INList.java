package com.sleepycat.je.dbi;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import com.sleepycat.je.DatabaseException;
import com.sleepycat.je.tree.IN;
import de.ovgu.cide.jakutil.*;
import com.sleepycat.je.latch.Latch;
import com.sleepycat.je.latch.LatchSupport;

public class INList {

    private static final String DEBUG_NAME = INList.class.getName();

    private SortedSet ins = null;

    private EnvironmentImpl envImpl;

    INList(EnvironmentImpl envImpl) {
        this.envImpl = envImpl;
        ins = new TreeSet();
        addedINs = new HashSet();
        majorLatch = LatchSupport.makeLatch(DEBUG_NAME + " Major Latch", envImpl);
        minorLatch = LatchSupport.makeLatch(DEBUG_NAME + " Minor Latch", envImpl);
        updateMemoryUsage = true;
    }

    /**
     * Used only by tree verifier when validating INList. Must be called with
     * orig.majorLatch acquired.
     */
    public INList(INList orig, EnvironmentImpl envImpl) throws DatabaseException {
        ins = new TreeSet(orig.getINs());
        addedINs = new HashSet();
        this.envImpl = envImpl;
        majorLatch = LatchSupport.makeLatch(DEBUG_NAME + " Major Latch", envImpl);
        minorLatch = LatchSupport.makeLatch(DEBUG_NAME + " Minor Latch", envImpl);
        updateMemoryUsage = false;
    }

    public SortedSet getINs() {
        return ins;
    }

    public int getSize() {
        return ins.size();
    }

    /**
     * An IN has just come into memory, add it to the list.
     */
    public void add(IN in) throws DatabaseException {
        new INList_add(this, in).execute();
    }

    private void addAndSetMemory(Set set, IN in) {
        new INList_addAndSetMemory(this, set, in).execute();
    }

    /**
     * An IN is getting evicted or is displaced by recovery.  Caller is
     * responsible for acquiring the major latch before calling this and
     * releasing it when they're done.
     */
    public void removeLatchAlreadyHeld(IN in) throws DatabaseException {
        assert majorLatch.isOwner();
        boolean removeDone = ins.remove(in);
        if (!removeDone) {
            minorLatch.acquire();
            try {
                removeDone = addedINs.remove(in);
                dumpAddedINsIntoMajorSet();
            } finally {
                minorLatch.release();
            }
        }
        removeDone = removeDone;
        assert removeDone;
        if (updateMemoryUsage) {
            envImpl.getMemoryBudget().updateTreeMemoryUsage(in.getAccumulatedDelta() - in.getInMemorySize());
            in.setInListResident(false);
        }
    }

    /**
     * An IN is getting swept or is displaced by recovery.
     */
    public void remove(IN in) throws DatabaseException {
        assert LatchSupport.countLatchesHeld() == 0;
        majorLatch.acquire();
        try {
            removeLatchAlreadyHeld(in);
        } finally {
            releaseMajorLatch();
        }
    }

    public SortedSet tailSet(IN in) throws DatabaseException {
        assert majorLatch.isOwner();
        return ins.tailSet(in);
    }

    public IN first() throws DatabaseException {
        assert majorLatch.isOwner();
        return (IN) ins.first();
    }

    /**
     * Return an iterator over the main 'ins' set.  Returned iterator will not
     * show the elements in addedINs.
     * The major latch should be held before entering.  The caller is
     * responsible for releasing the major latch when they're finished with the
     * iterator.
     * @return an iterator over the main 'ins' set.
     */
    public Iterator iterator() {
        assert majorLatch.isOwner();
        return ins.iterator();
    }

    /**
     * Clear the entire list during recovery and at shutdown.
     */
    public void clear() throws DatabaseException {
        assert LatchSupport.countLatchesHeld() == 0;
        majorLatch.acquire();
        minorLatch.acquire();
        ins.clear();
        addedINs.clear();
        minorLatch.release();
        releaseMajorLatch();
        if (updateMemoryUsage) {
            envImpl.getMemoryBudget().refreshTreeMemoryUsage(0);
        }
    }

    public void dump() {
        System.out.println("size=" + getSize());
        Iterator iter = ins.iterator();
        while (iter.hasNext()) {
            IN theIN = (IN) iter.next();
            System.out.println("db=" + theIN.getDatabase().getId() + " nid=: " + theIN.getNodeId() + "/" + theIN.getLevel());
        }
    }

    @MethodObject
    static class INList_add {

        INList_add(INList _this, IN in) {
            this._this = _this;
            this.in = in;
        }

        void execute() throws DatabaseException {
            enteredWithLatchHeld = _this.majorLatch.isOwner();
            addToMajor = true;
            try {
                if (enteredWithLatchHeld) {
                    addToMajor = false;
                } else {
                    if (!(_this.majorLatch.acquireNoWait())) {
                        addToMajor = false;
                    }
                }
                if (addToMajor) {
                    _this.addAndSetMemory(_this.ins, in);
                } else {
                    _this.minorLatch.acquire();
                    try {
                        _this.addAndSetMemory(_this.addedINs, in);
                    } finally {
                        _this.minorLatch.release();
                    }
                    if (!enteredWithLatchHeld) {
                        if (_this.majorLatch.acquireNoWait()) {
                            try {
                                _this.latchMinorAndDumpAddedINs();
                            } finally {
                                _this.releaseMajorLatch();
                            }
                        }
                    }
                }
            } finally {
                if (addToMajor) {
                    _this.releaseMajorLatchIfHeld();
                }
            }
        }

        protected INList _this;

        protected IN in;

        protected boolean enteredWithLatchHeld;

        protected boolean addToMajor;
    }

    @MethodObject
    static class INList_addAndSetMemory {

        INList_addAndSetMemory(INList _this, Set set, IN in) {
            this._this = _this;
            this.set = set;
            this.in = in;
        }

        void execute() {
            addOk = set.add(in);
            assert addOk : "failed adding in " + in.getNodeId();
            if (_this.updateMemoryUsage) {
                mb = _this.envImpl.getMemoryBudget();
                mb.updateTreeMemoryUsage(in.getInMemorySize());
                in.setInListResident(true);
            }
        }

        protected INList _this;

        protected Set set;

        protected IN in;

        protected boolean addOk;

        protected MemoryBudget mb;
    }

    private boolean updateMemoryUsage;

    private Set addedINs = null;

    private Latch majorLatch;

    private Latch minorLatch;

    /**
     * The locking hierarchy is:
     * 1. INList major latch.
     * 2. IN latch.
     * In other words, the INList major latch must be taken before any IN
     * latches to avoid deadlock.
     */
    public void latchMajor() throws DatabaseException {
        assert LatchSupport.countLatchesHeld() == 0;
        majorLatch.acquire();
    }

    public void releaseMajorLatchIfHeld() throws DatabaseException {
        if (majorLatch.isOwner()) {
            releaseMajorLatch();
        }
    }

    public void releaseMajorLatch() throws DatabaseException {
        latchMinorAndDumpAddedINs();
        majorLatch.release();
    }

    private void dumpAddedINsIntoMajorSet() {
        if (addedINs.size() > 0) {
            ins.addAll(addedINs);
            addedINs.clear();
        }
    }

    void latchMinorAndDumpAddedINs() throws DatabaseException {
        latchMinor();
        try {
            dumpAddedINsIntoMajorSet();
        } finally {
            releaseMinorLatch();
        }
    }

    private void latchMinor() throws DatabaseException {
        minorLatch.acquire();
    }

    private void releaseMinorLatch() throws DatabaseException {
        minorLatch.release();
    }
}
