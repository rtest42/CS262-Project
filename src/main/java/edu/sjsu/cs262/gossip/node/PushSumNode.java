package edu.sjsu.cs262.gossip.node;

import edu.sjsu.cs262.gossip.net.Message;
import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.sim.SimClock;

/**
 * Implements the Push-Sum gossip algorithm described by Kempe et al.
 * <p>
 * Unlike pairwise averaging, Push-Sum does not directly exchange
 * the current estimates between two nodes.
 * <p>
 * Instead, every node maintains two quantities:
 * <p>
 * s = sum component
 * w = weight component
 * <p>
 * The node's current estimate is calculated as:
 * <p>
 * estimate = s / w
 * <p>
 * During every clock tick, the node:
 * <p>
 * 1. Selects a random neighbor.
 * 2. Divides its sum and weight into two equal portions.
 * 3. Keeps one half locally.
 * 4. Sends the other half to the selected neighbor.
 * <p>
 * When a node receives a Share message, it adds the
 * received sum and weight to its own values.
 * <p>
 * Under ideal conditions, where no mass is lost, the
 * estimates converge toward the original network-wide mean.
 * <p>
 * If messages are dropped or sent to dead nodes, some mass
 * disappears. This can introduce bias into the final estimates.
 *
 * @see GossipNode
 * @see Message.Share
 * @see Network
 */
public class PushSumNode extends GossipNode {

    /**
     * Constructs a PushSumNode.
     * <p>
     * Initializes the common node properties through
     * the GossipNode constructor.
     * <p>
     * The initial mass is established by the parent class:
     * <p>
     * s = initialValue
     * w = 1.0
     * <p>
     * Therefore, the initial estimate is:
     * <p>
     * estimate = initialValue / 1.0
     *
     * @param id unique node identifier
     * @param x horizontal coordinate
     * @param y vertical coordinate
     * @param initialValue initial temperature reading
     * @param net network used for message communication
     * @param clock simulation clock
     * @param seed random seed for this node
     */
    public PushSumNode(
            int id,
            double x,
            double y,
            double initialValue,
            Network net,
            SimClock clock,
            long seed) {

        // Initialize the inherited GossipNode state.
        super(id, x, y, initialValue, net, clock, seed);
    }

    /**
     * Executes one Push-Sum operation when the node's
     * scheduled clock tick occurs.
     * <p>
     * The node selects a random neighbor and transfers
     * half of its current sum and weight.
     * <p>
     * For example:
     * <p>
     * Before:
     * s = 40, w = 2
     * <p>
     * Sent:
     * s = 20, w = 1
     * <p>
     * Retained:
     * s = 20, w = 1
     * <p>
     * The node keeps half of its mass and attempts to
     * distribute the remaining half to another node.
     */
    @Override
    protected void onTick() {

        // Randomly select one neighbor to receive a share.
        int target = this.pickNeighbor();

        // If there are no neighbors, skip this tick.
        // The node retains all its current mass.
        if (target < 0) return;

        // Retrieve the node's current sum and weight.
        //
        // mass() returns an immutable Mass snapshot
        // containing both values.
        Mass m = mass();

        // Calculate half of the current sum.
        double s = m.s() / 2;

        // Calculate half of the current weight.
        double w = m.w() / 2;

        // Keep half of the original mass locally.
        //
        // The node's new local state becomes:
        // s = original sum / 2
        // w = original weight / 2
        this.setMass(s, w);

        // Send the other half to the selected neighbor.
        //
        // pushShare() creates a Message.Share and sends it
        // through the Network.
        //
        // If the message is lost, the transferred mass
        // is not automatically restored in this basic version.
        this.pushShare(target, s, w);
    }

    /**
     * Processes incoming messages from other gossip nodes.
     * <p>
     * PushSumNode only processes Message.Share messages.
     * <p>
     * When a share arrives, the node adds the received
     * sum and weight to its existing mass.
     * <p>
     * For example:
     * <p>
     * Current mass:
     * s = 10, w = 0.5
     * <p>
     * Received share:
     * s = 20, w = 1
     * <p>
     * Updated mass:
     * s = 30, w = 1.5
     * <p>
     * The estimate is then:
     * 30 / 1.5 = 20
     *
     * @param m incoming message
     */
    @Override
    protected void onMessage(Message m) {

        // Check whether the incoming message is a Share.
        //
        // Pattern matching extracts the sender ID, sum,
        // and weight directly from the message.
        if (m instanceof Message.Share(int from, double s, double w)) {

            // Retrieve this node's current sum and weight.
            Mass cur = this.mass();

            // Add the received sum and weight to the
            // node's existing mass.
            //
            // Both quantities are updated together.
            //
            // This preserves the total sum and weight
            // when the message is successfully delivered.
            this.setMass(
                    cur.s() + s,
                    cur.w() + w
            );
        }
    }

    /**
     * Sends a portion of this node's mass to another node.
     * <p>
     * The method creates a Message.Share containing:
     * <p>
     * - The sender's ID.
     * - The sum being transferred.
     * - The weight being transferred.
     * <p>
     * The message is sent through the Network, which handles
     * message delivery, random message loss, and dead targets.
     * <p>
     * This basic implementation sends and forgets.
     * <p>
     * If the message is dropped, the sender does not recover
     * the transferred mass.
     * <p>
     * Subclasses can override this method to implement
     * alternative delivery behavior, such as refunding
     * dropped shares.
     *
     * @param target ID of the receiving node
     * @param s sum component being transferred
     * @param w weight component being transferred
     */
    protected void pushShare(int target, double s, double w) {

        // Construct and send a Share message.
        //
        // id identifies the sending node.
        // target identifies the receiving node.
        // s and w represent the transferred mass.
        this.net.send(
                target,
                new Message.Share(this.id, s, w)
        );
    }
}
