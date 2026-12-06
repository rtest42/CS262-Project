package edu.sjsu.cs262.gossip.node;

import edu.sjsu.cs262.gossip.net.Message;
import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.sim.SimClock;

/**
 * Implements the pairwise averaging gossip algorithm described
 * by Boyd et al.
 * <p>
 * Each node communicates with one randomly selected neighbor
 * through a request/reply exchange.
 * <p>
 * The basic operation works as follows:
 * <p>
 * 1. An initiator sends its current value to a neighbor.
 * 2. The receiver calculates a new average.
 * 3. The receiver updates its own value.
 * 4. The receiver sends a Reply containing the change
 *    that the initiator must apply.
 * 5. The initiator updates its value after receiving the Reply.
 * <p>
 * Mass conservation:
 * <p>
 * The initiator does not change its value while waiting for
 * a response. It temporarily marks itself as pending.
 * <p>
 * While pending, it rejects incoming requests with Busy.
 * This prevents simultaneous exchanges from interfering
 * with one another.
 * <p>
 * If a request receives no response, it eventually times out.
 * The initiator keeps its original value.
 * <p>
 * Late Replies are still applied because the responder may
 * already have updated its own value.
 * <p>
 * One remaining source of mass loss is a Reply dropped by
 * the network after the responder has already updated.
 * <p>
 * This loss is tracked by Network.Stats.lostS.
 *
 * @see GossipNode
 * @see Message
 * @see Network
 */
public class PairwiseNode extends GossipNode {

    // Maximum number of mean clock ticks an initiator waits
    // before giving up on an unanswered request.
    private static final int TIMEOUT_TICKS = Integer.getInteger("gossip.timeoutTicks", 10);

    // Indicates whether this node currently has an
    // outstanding request awaiting a response.
    private boolean pending;

    // ID of the neighbor currently involved in the exchange.
    private int pendingTarget;

    // Sequence number of the outstanding request.
    // Used to match incoming replies with the correct request.
    private int pendingSeq;

    // Generates unique sequence numbers for this node's requests.
    private int seqCounter;

    // Deadline after which an unanswered request expires.
    // Stored using System.nanoTime() time units.
    private long deadline;

    /**
     * Constructs a PairwiseNode.
     * <p>
     * Initializes the common node state through the GossipNode
     * constructor.
     *
     * @param id unique node identifier
     * @param x horizontal coordinate
     * @param y vertical coordinate
     * @param initialValue initial temperature reading
     * @param net network used for message communication
     * @param clock simulation clock
     * @param seed random seed for this node
     */
    public PairwiseNode(
            int id,
            double x,
            double y,
            double initialValue,
            Network net,
            SimClock clock,
            long seed) {

        // Initialize the common GossipNode properties.
        super(id, x, y, initialValue, net, clock, seed);
    }

    /**
     * Represents the result of a pairwise exchange.
     * <p>
     * The exchange produces two new values:
     * <p>
     * initiator = new value assigned to the requesting node.
     * responder = new value assigned to the receiving node.
     * <p>
     * Both values must add up to the original combined value
     * to preserve mass.
     *
     * @param initiator new value for the initiating node
     * @param responder new value for the responding node
     */
    protected record Exchange(double initiator, double responder) {
    }

    /**
     * Returns the momentum value attached to an outgoing request.
     * <p>
     * The basic pairwise averaging algorithm does not use momentum,
     * so this method returns zero.
     * <p>
     * Subclasses can override this method to include momentum
     * in their averaging calculations.
     *
     * @return momentum associated with the request
     */
    protected double momentum() {

        // Standard pairwise averaging has no momentum component.
        return 0;
    }

    /**
     * Calculates the new values for both participants.
     * <p>
     * The responder determines the result of the exchange.
     * Both nodes receive the same average in the basic algorithm.
     * <p>
     * The conservation requirement is:
     * <p>
     * initiatorNew + responderNew =
     * initiatorOld + responderOld
     * <p>
     * Subclasses can override this method to implement
     * alternative exchange rules, such as momentum-based averaging.
     *
     * @param initiatorValue value originally sent by the initiator
     * @param initiatorMomentum momentum supplied by the initiator
     * @param responderValue current value of the responder
     * @return new values for both participants
     */
    protected Exchange exchange(
            double initiatorValue,
            double initiatorMomentum,
            double responderValue) {

        // Calculate the arithmetic average of both values.
        double avg = (initiatorValue + responderValue) / 2;

        // Assign the average to both participants.
        return new Exchange(avg, avg);
    }

    /**
     * Hook called after an exchange changes a node's value.
     * <p>
     * The default implementation does nothing.
     * <p>
     * Subclasses can override this method to update additional
     * algorithm-specific state after an exchange.
     * <p>
     * For example, a momentum-based algorithm may use this hook
     * to update its momentum variable.
     *
     * @param oldValue value before the exchange
     * @param newValue value after the exchange
     */
    protected void onExchanged(double oldValue, double newValue) {

        // No additional action is required for basic pairwise averaging.
    }

    /**
     * Returns the node's current pairwise averaging value.
     * <p>
     * PairwiseNode stores its value in the sum component s
     * of the inherited Mass object.
     * <p>
     * The weight remains equal to 1.0.
     * <p>
     * Therefore:
     * <p>
     * value = s / 1.0 = s
     *
     * @return current node value
     */
    private double value() {

        // Retrieve the current sum component.
        return mass().s();
    }

    /**
     * Checks whether the current outstanding request has expired.
     * <p>
     * If the deadline has passed, the node clears its pending flag.
     * <p>
     * This allows the node to initiate another exchange instead
     * of waiting indefinitely for a response that may never arrive.
     * <p>
     * The node does not change its value when a request expires.
     */
    private void expirePending() {

        // Check whether a request is pending and its deadline passed.
        if (this.pending && System.nanoTime() > this.deadline) {

            // Allow the node to initiate another exchange.
            this.pending = false;
        }
    }

    // ---------------------------------------------------------
    // NODE CLOCK TICK
    // ---------------------------------------------------------

    /**
     * Executes one pairwise averaging operation when the
     * node's scheduled clock tick occurs.
     * <p>
     * The node:
     * <p>
     * 1. Checks whether its previous request has expired.
     * 2. Checks whether another request is still pending.
     * 3. Selects a random neighbor.
     * 4. Creates a new request with its current value.
     * 5. Sends the request through the network.
     * <p>
     * The initiator does not modify its value at this stage.
     * It waits for the responder to send a Reply.
     */
    @Override
    protected void onTick() {

        // Check whether an outstanding request has timed out.
        this.expirePending();

        // If another exchange is still pending, do nothing.
        // A node can only initiate one exchange at a time.
        if (this.pending) return;

        // Randomly select one neighboring node.
        int target = this.pickNeighbor();

        // If there are no available neighbors, skip this tick.
        if (target < 0) return;

        // Mark this node as waiting for a response.
        this.pending = true;

        // Remember the selected neighbor's ID.
        this.pendingTarget = target;

        // Generate a new sequence number for this request.
        // This allows the node to identify the corresponding Reply.
        this.pendingSeq = ++this.seqCounter;

        // Calculate the request timeout deadline.
        //
        // TIMEOUT_TICKS specifies the number of mean clock
        // intervals to wait before considering the request expired.
        this.deadline = System.nanoTime()
                + TIMEOUT_TICKS * this.clock.meanTickNanos();

        // Send a Request containing:
        // - This node's ID.
        // - The request sequence number.
        // - The current value.
        // - The momentum value (zero for basic pairwise averaging).
        //
        // The initiator keeps its current value unchanged
        // until it receives a Reply.
        boolean delivered = this.net.send(
                target,
                new Message.Request(
                        this.id,
                        this.pendingSeq,
                        this.value(),
                        this.momentum()
                )
        );

        if (!delivered && this.detectsFailedSends())

            // Message was dropped; try again next tick
            this.pending = false;
    }

    // ---------------------------------------------------------
    // INCOMING MESSAGE HANDLING
    // ---------------------------------------------------------

    /**
     * Processes incoming messages from other gossip nodes.
     * <p>
     * PairwiseNode handles three relevant message types:
     * <p>
     * Request:
     * Another node wants to perform an averaging exchange.
     * <p>
     * Reply:
     * Another node has completed an exchange and sends
     * the value change that this node must apply.
     * <p>
     * Busy:
     * Another node cannot accept the request because it
     * already has an outstanding exchange.
     * <p>
     * Messages belonging to other algorithms are ignored.
     *
     * @param m incoming message
     */
    @Override
    protected void onMessage(Message m) {

        // Check whether the node's own outstanding request
        // has expired before processing the incoming message.
        this.expirePending();

        // Determine the message type and execute the appropriate action.
        switch (m) {

            // -------------------------------------------------
            // CASE 1: RECEIVING A REQUEST
            // -------------------------------------------------

            case Message.Request(
                    int from,
                    int seq,
                    double theirValue,
                    double theirMomentum) -> {

                // If this node already has an outstanding request,
                // it cannot safely participate in another exchange.
                if (this.pending) {

                    // Send Busy to tell the requesting node
                    // that this node is currently unavailable.
                    this.net.send(
                            from,
                            new Message.Busy(this.id, seq)
                    );

                } else {

                    // Save this node's current value before the exchange.
                    double old = this.value();

                    // Calculate the new values for both participants.
                    //
                    // theirValue = initiator's original value.
                    // theirMomentum = initiator's momentum.
                    // old = responder's current value.
                    Exchange r = this.exchange(
                            theirValue,
                            theirMomentum,
                            old
                    );

                    // Update the responder's own value.
                    //
                    // The weight remains 1.0 for pairwise averaging.
                    this.setMass(r.responder(), 1.0);

                    // Notify subclasses that an exchange occurred.
                    // This allows additional state, such as momentum,
                    // to be updated if necessary.
                    this.onExchanged(old, r.responder());

                    // Calculate the change the initiator must apply.
                    //
                    // The initiator originally had theirValue.
                    // Its new value should be r.initiator().
                    //
                    // delta = new initiator value - original value.
                    //
                    // Sending a delta instead of an absolute value
                    // allows the initiator to apply the change even
                    // if other exchanges have occurred in the meantime.
                    //
                    // Conservation requirement:
                    // r.initiator() + r.responder()
                    // = theirValue + old
                    Message.Reply reply = new Message.Reply(
                            this.id,
                            seq,
                            r.initiator() - theirValue
                    );

                    if (!this.net.send(from, reply) && this.detectsFailedSends()) {
                        this.net.refund(reply);
                        this.setMass(old, 1.0);
                        this.onReverted();
                    }
                }
            }

            // -------------------------------------------------
            // CASE 2: RECEIVING A REPLY
            // -------------------------------------------------

            case Message.Reply(
                    int from,
                    int seq,
                    double delta) -> {

                // Save the current value before applying the Reply.
                double old = this.value();

                // Apply the received change to the current value.
                //
                // IMPORTANT:
                // Every Reply is applied, even if it arrives late.
                //
                // The responder has already updated its own value.
                // Therefore, ignoring the Reply would break
                // mass conservation.
                this.setMass(old + delta, 1.0);

                // Notify subclasses that the value has changed.
                this.onExchanged(old, old + delta);

                // Check whether this Reply corresponds to the
                // currently outstanding request.
                //
                // Both the sender ID and sequence number must match.
                if (this.pending
                        && from == this.pendingTarget
                        && seq == this.pendingSeq) {

                    // The matching exchange is complete.
                    // The node can initiate another request.
                    this.pending = false;
                }
            }

            // -------------------------------------------------
            // CASE 3: RECEIVING A BUSY MESSAGE
            // -------------------------------------------------

            case Message.Busy(
                    int from,
                    int seq) -> {

                // Check whether the Busy message corresponds
                // to the node's currently outstanding request.
                if (this.pending
                        && from == this.pendingTarget
                        && seq == this.pendingSeq) {

                    // The selected neighbor cannot participate.
                    // Clear the pending state so another exchange
                    // can be attempted on a future tick.
                    this.pending = false;
                }
            }

            // -------------------------------------------------
            // CASE 4: MESSAGES FROM OTHER ALGORITHMS
            // -------------------------------------------------

            // These message types belong to Push-Sum or Hybrid.
            // PairwiseNode does not process them.
            case Message.Share _,
                 Message.PairRequest _,
                 Message.PairReply _ -> {
            }
        }
    }

    /** Idealized failure detection (like Kempe's take-back). Plain pairwise has none. */
    protected boolean detectsFailedSends() { return false; }

    /** Called after a responder undid an exchange. */
    protected void onReverted() {}
}
