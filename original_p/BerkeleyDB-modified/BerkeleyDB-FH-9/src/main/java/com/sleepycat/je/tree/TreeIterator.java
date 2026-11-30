package com.sleepycat.je.tree;

import java.util.Iterator;
import java.util.NoSuchElementException;
import com.sleepycat.je.DatabaseException;
import de.ovgu.cide.jakutil.*;
import com.sleepycat.je.latch.LatchNotHeldException;

public final class TreeIterator implements Iterator {

    private Tree tree;

    private BIN nextBin;

    private int index;

    public TreeIterator(Tree tree) throws DatabaseException {
        nextBin = (BIN) tree.getFirstNode();
        if (nextBin != null) {
            nextBin.releaseLatch();
        }
        index = -1;
        this.tree = tree;
    }

    public boolean hasNext() {
        boolean ret = false;
        try {
            if (nextBin != null) {
                nextBin.latch();
            }
            advance();
            ret = (nextBin != null) && (index < nextBin.getNEntries());
        } catch (DatabaseException e) {
        } finally {
            try {
                if (nextBin != null) {
                    nextBin.releaseLatch();
                }
            } catch (LatchNotHeldException e) {
            }
        }
        return ret;
    }

    public Object next() {
        Object ret = null;
        try {
            if (nextBin == null) {
                throw new NoSuchElementException();
            }
            nextBin.latch();
            ret = nextBin.getKey(index);
        } catch (DatabaseException e) {
        } finally {
            try {
                if (nextBin != null) {
                    nextBin.releaseLatch();
                }
            } catch (LatchNotHeldException e) {
            }
        }
        return ret;
    }

    public void remove() {
        throw new UnsupportedOperationException();
    }

    private void advance() throws DatabaseException {
        while (nextBin != null) {
            if (++index < nextBin.getNEntries()) {
                return;
            }
            nextBin = tree.getNextBin(nextBin, false);
            index = -1;
        }
    }
}
