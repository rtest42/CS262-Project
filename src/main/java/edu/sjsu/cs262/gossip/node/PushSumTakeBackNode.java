
package edu.sjsu.cs262.gossip.node;

import edu.sjsu.cs262.gossip.net.Message;
import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.sim.SimClock;

/**
 * Implements Push-Sum with a take-back failure rule.
 * <p>
 * This class extends PushSumNode and modifies how messages
 * are handled when a node attempts to send a share.
 * <p>
 * In ordinary Push-Sum:
 * <p>
 * 1. A node splits its sum and weight in half.
 * 2. It keeps one half.
 * 3. It sends the other half to a neighbor.
 * 4. If the message is lost, the transferred mass disappears.
 * <p>
 * In PushSumTakeBackNode:
 * <p>
 * 1. A node splits its sum and weight in half.
 * 2. It keeps one half.
 * 3. It attempts to send the other half to a neighbor.
 * 4. If delivery fails, it restores the transferred mass.
 * <p>
 * This prevents mass from being lost merely because a
 * message was dropped or its destination was unavailable.
 * <p>
 * IMPORTANT ASSUMPTION:
 * <p>
 * This implementation uses idealized failure detection.
 * The sender immediately knows whether the message reached
 * the destination.
 * <p>
 * In a real distributed system, acknowledgments would be
 * required to determine successful delivery.
 * <p>
 * A lost acknowledgment could also cause duplicate recovery
 * or double-counting unless additional coordination is used.
 * <p>
 * This mechanism does not protect mass held by a node that
 * crashes, or mass delivered to a node immediately before
 * that node crashes.
 *
 * @see PushSumNode
 * @see Network
 * @see Message.Share
 */
public class PushSumTakeBackNode extends PushSumNode {

    /**
     * Constructs a PushSumTakeBackNode.
     * <p>
     * Initializes the common node properties using the
     * PushSumNode constructor.
     * <p>
     * The actual Push-Sum splitting and receiving behavior
     * are inherited from PushSumNode.
     * <p>
     * Only the sending behavior is overridden.
     *
     * @param id unique node identifier
     * @param x horizontal coordinate
     * @param y vertical coordinate
     * @param initialValue initial temperature reading
     * @param net network used for communication
     * @param clock simulation clock
     * @param seed random seed for the node
     */
    public PushSumTakeBackNode(
            int id,
            double x,
            double y,
            double initialValue,
            Network net,
            SimClock clock,
            long seed) {

        // Call the PushSumNode constructor.
        //
        // This initializes the inherited GossipNode state
        // and establishes the initial sum and weight.
        super(id, x, y, initialValue, net, clock, seed);
    }

    /**
     * Attempts to send a portion of this node's mass
     * to a neighboring node.
     * <p>
     * Unlike ordinary Push-Sum, this implementation checks
     * whether the message was successfully delivered.
     * <p>
     * If delivery succeeds:
     * - The receiver gets the Share message.
     * - The sender keeps only the half retained in onTick().
     * - No further action is necessary.
     * <p>
     * If delivery fails:
     * - The Network records the message's mass as lost.
     * - refund() reverses that lost-mass bookkeeping.
     * - The sender restores the transferred sum and weight.
     * <p>
     * This ensures that failed transmissions do not permanently
     * remove mass from the network.
     *
     * @param target ID of the intended receiving node
     * @param s sum component being transferred
     * @param w weight component being transferred
     */
    @Override
    protected void pushShare(int target, double s, double w) {

        // Create a Share message containing the mass
        // that this node wants to transfer.
        //
        // id = sender's ID.
        // s  = sum being transferred.
        // w  = weight being transferred.
        Message.Share share = new Message.Share(this.id, s, w);

        // Attempt to send the message through the Network.
        //
        // net.send() returns:
        // true  = message successfully delivered to the inbox.
        // false = message dropped, or target dead/unknown.
        if (!this.net.send(target, share)) {

            // Reverse the lost-mass bookkeeping performed
            // by Network when the message failed.
            //
            // This subtracts the share's sum and weight
            // from the network's lostS and lostW counters.
            this.net.refund(share);

            // Retrieve the node's current mass.
            //
            // At this point, onTick() has already divided
            // the original mass in half.
            Mass cur = mass();

            // Restore the sum and weight that were supposed
            // to be transferred to the receiving node.
            //
            // The node now has its original mass again.
            this.setMass(
                    cur.s() + s,
                    cur.w() + w
            );
        }

        // If delivery succeeds, nothing else happens.
        // The receiving node will process the Share message
        // and add the received sum and weight to its own mass.
    }
}
