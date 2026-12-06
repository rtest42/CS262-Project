package edu.sjsu.cs262.gossip.node;

import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.sim.SimClock;

/** Momentum-inspired pairwise gossip with the same idealized failure detection as PairwiseTakeBackNode. */
public class MomentumTakeBackNode extends MomentumNode {

    public MomentumTakeBackNode(int id, double x, double y, double initialValue,
                                Network net, SimClock clock, long seed) {
        super(id, x, y, initialValue, net, clock, seed);
    }

    @Override
    protected boolean detectsFailedSends() { return true; }
}
