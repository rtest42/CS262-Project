package edu.sjsu.cs262.gossip.node;

import edu.sjsu.cs262.gossip.net.Message;
import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.sim.SimClock;

/**
 * Push-sum with Kempe's failure rule (Kempe, Dobra, Gehrke 2003, Section 2.2):
 * if a pushed share was not delivered, the sender keeps it instead of losing it.
 *
 * IDEALIZED DETECTION: the sender learns instantly and exactly whether the message arrived, whether it was
 * dropped by the network or sent to a dead or unknown node. A real system would need acknowledgments,
 * and a lost acknowledgment could count the same mass twice. Mass inside a node that crashes, and mass
 * delivered to a node just before it crashes, is still lost: this rule does not cover those.
 */
public class PushSumTakeBackNode extends PushSumNode {

    public PushSumTakeBackNode(int id, double x, double y, double initialValue,
                               Network net, SimClock clock, long seed) {
        super(id, x, y, initialValue, net, clock, seed);
    }

    @Override
    protected void pushShare(int target, double s, double w) {
        var share = new Message.Share(id, s, w);
        if (!net.send(target, share)) {
            net.refund(share);                       // undo the "lost mass" bookkeeping for this message
            var cur = mass();
            setMass(cur.s() + s, cur.w() + w);       // take the share back
        }
    }
}