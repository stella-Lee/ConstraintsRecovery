package com.sleepycat.je.tree;

import java.util.Iterator;
import java.util.NoSuchElementException;
import com.sleepycat.je.DatabaseException;
import de.ovgu.cide.jakutil.*;

/**
 * TreeIterator implements an Iterator over Tree's.  Not protected
 * against insertions like cursors.
 */
public final class TreeIterator implements Iterator {

    private Tree tree;

    private BIN nextBin;

    private int index;

    public TreeIterator(Tree tree) throws DatabaseException {
        nextBin = (BIN) tree.getFirstNode();
        index = -1;
        this.tree = tree;
    }

    public boolean hasNext() {
        boolean ret = false;
        try {
            advance();
            ret = (nextBin != null) && (index < nextBin.getNEntries());
        } catch (DatabaseException e) {
        } finally {
        }
        return ret;
    }

    public Object next() {
        Object ret = null;
        {
            if (nextBin == null) {
                throw new NoSuchElementException();
            }
            ret = nextBin.getKey(index);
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
