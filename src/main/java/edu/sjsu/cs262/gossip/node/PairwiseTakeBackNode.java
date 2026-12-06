package edu.sjsu.cs262.gossip.node;

import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.sim.SimClock;

/**
 * Pairwise averaging with the same idealized failure detection as PushSumTakeBackNode:
 * the sender of a message learns instantly and exactly whether it arrived.
 *  - A request that did not arrive is dropped at once (no 10-tick wait): the node simply tries again next tick.
 *  - A reply that did not arrive is undone: the responder puts its value back, so no mass is lost.
 * Real systems would need acknowledgments, which can themselves be lost. Mass held by a node that crashes, or
 * delivered to a node just before it crashes, is still lost.
 */
public class PairwiseTakeBackNode extends PairwiseNode {

    public PairwiseTakeBackNode(int id, double x, double y, double initialValue,
                                Network net, SimClock clock, long seed) {
        super(id, x, y, initialValue, net, clock, seed);
    }

    @Override
    protected boolean detectsFailedSends() { return true; }
}
