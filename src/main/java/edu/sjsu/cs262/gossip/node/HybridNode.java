package edu.sjsu.cs262.gossip.node;

import edu.sjsu.cs262.gossip.net.Message;
import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.sim.SimClock;

import java.util.concurrent.atomic.LongAdder;

/**
 * Implements a hybrid gossip algorithm combining Push-Sum
 * and Pairwise Averaging.
 * <p>
 * The node maintains two values:
 * <p>
 * s = sum
 * w = weight
 * <p>
 * Its current estimate is:
 * <p>
 * estimate = s / w
 * <p>
 * The algorithm dynamically chooses between two communication
 * strategies depending on how much its estimate is changing.
 * <p>
 * STRATEGY 1: PAIRWISE AVERAGING
 * <p>
 * Used when the estimate is changing significantly.
 * <p>
 * - Sends a {@code PairRequest} to a randomly selected neighbor.
 * - The receiver calculates how much mass should be transferred.
 * - The receiver sends a {@code PairReply} containing the amounts
 *   the initiator must add to its own mass.
 * - Requires two messages when both messages are delivered.
 * <p>
 * STRATEGY 2: PUSH-SUM
 * <p>
 * Used when the estimate is relatively stable.
 * <p>
 * - Keeps half of the current sum and weight.
 * - Sends the other half to a random neighbor.
 * - Uses one message when delivery succeeds.
 * - Inherits the take-back mechanism from {@code PushSumTakeBackNode}.
 * <p>
 * ADAPTIVE DECISION:
 * <p>
 * The node monitors the acceleration of its estimate.
 * <p>
 * Velocity = current estimate - previous estimate
 * <p>
 * Acceleration = current velocity - previous velocity
 * <p>
 * A smoothed absolute acceleration above {@code THRESHOLD}
 * indicates that the estimate is still changing significantly.
 * <p>
 * In that case, the node prefers Pairwise Averaging.
 * <p>
 * Otherwise, it uses Push-Sum to reduce communication overhead.
 * <p>
 * When there is insufficient motion history, the node
 * initially prefers Pairwise Averaging.
 * <p>
 * MASS CONSERVATION:
 * <p>
 * Pairwise exchanges transfer changes in both s and w.
 * The receiver moves first, and the initiator applies the
 * corresponding changes when the reply arrives.
 * <p>
 * A lost {@code PairReply} can still cause mass loss.
 *
 * @see PushSumTakeBackNode
 * @see PushSumNode
 * @see Message.PairRequest
 * @see Message.PairReply
 */
public class HybridNode extends PushSumTakeBackNode {

    /**
     * Acceleration threshold used to choose between
     * Pairwise Averaging and Push-Sum.
     * <p>
     * The default threshold is 0.02.
     * <p>
     * It can be changed when launching the Java application:
     * <p>
     * -Dhybrid.threshold=0.05
     * <p>
     * Higher threshold:
     * More Push-Sum operations, fewer messages, potentially slower convergence.
     * <p>
     * Lower threshold:
     * More Pairwise operations, more messages, potentially faster convergence.
     * <p>
     * The threshold is read once when the class is initialized.
     */
    private static final double THRESHOLD =
            Double.parseDouble(
                    System.getProperty("hybrid.threshold", "0.02")
            );

    /**
     * Controls the exponential moving average used to smooth
     * the absolute acceleration.
     * <p>
     * A value of 0.3 means:
     * <p>
     * - 70% importance is given to the previous smoothed value.
     * - 30% importance is given to the newest acceleration.
     * <p>
     * This prevents the algorithm from reacting too strongly
     * to individual fluctuations.
     */
    private static final double SMOOTHING = 0.3;

    /**
     * Maximum time to wait for a pairwise response,
     * expressed in mean clock ticks.
     * <p>
     * If no matching response arrives before the deadline,
     * the node stops waiting for that exchange.
     */
    private static final int TIMEOUT_TICKS = 10;

    /**
     * Shared diagnostic counters.
     * <p>
     * PAIRWISE_TICKS counts the number of ticks that selected
     * Pairwise Averaging.
     * <p>
     * PUSH_TICKS counts the number of ticks that selected
     * Push-Sum.
     * <p>
     * LongAdder supports efficient concurrent updates because
     * all nodes share these static counters.
     */
    private static final LongAdder PAIRWISE_TICKS = new LongAdder();
    private static final LongAdder PUSH_TICKS = new LongAdder();

    /**
     * Returns the proportion of recorded ticks that used
     * Pairwise Averaging.
     * <p>
     * Formula:
     * <p>
     * Pairwise share =
     * Pairwise ticks / (Pairwise ticks + Push ticks)
     * <p>
     * For example:
     * <p>
     * Pairwise ticks = 600
     * Push ticks = 400
     * <p>
     * Result = 0.6, or 60%.
     * <p>
     * This is useful for evaluating how often the hybrid
     * algorithm selects each communication strategy.
     *
     * @return proportion of ticks using Pairwise Averaging
     */
    public static double pairwiseShare() {

        // Read the total number of pairwise ticks.
        double p = PAIRWISE_TICKS.sum();

        // Read the total number of Push-Sum ticks.
        double q = PUSH_TICKS.sum();

        // Avoid division by zero if no ticks have occurred.
        return p + q == 0 ? 0 : p / (p + q);
    }

    /**
     * Variables used to track the movement of this node's estimate.
     * <p>
     * These variables are only accessed by the node's own thread.
     */

    // Estimate recorded during the previous tick.
    // NaN means that no previous estimate has been recorded.
    private double lastEstimate = Double.NaN;

    // Velocity calculated during the previous tick.
    // NaN means that insufficient history is available.
    private double lastVelocity = Double.NaN;

    // Exponentially smoothed absolute acceleration.
    // NaN means that acceleration has not yet been calculated.
    private double smoothedAccel = Double.NaN;

    /**
     * Variables used to track an outstanding pairwise request.
     * <p>
     * A node can have at most one outstanding pairwise request
     * initiated by itself.
     * <p>
     * However, it can still perform Push-Sum operations while
     * waiting for the pairwise reply.
     */

    // True when this node is waiting for a pairwise response.
    private boolean pending;

    // ID of the neighbor receiving the PairRequest.
    private int pendingTarget;

    // Sequence number identifying the outstanding request.
    private int pendingSeq;

    // Counter used to generate unique request sequence numbers.
    private int seqCounter;

    // Deadline after which the outstanding request expires.
    private long deadline;

    /**
     * Constructs a HybridNode.
     * <p>
     * Initializes the node through PushSumTakeBackNode.
     * <p>
     * Therefore, it inherits:
     * <p>
     * - The common node state from GossipNode.
     * - The Push-Sum algorithm from PushSumNode.
     * - The failed-share recovery mechanism from PushSumTakeBackNode.
     * <p>
     * The hybrid behavior is implemented by overriding
     * onTick() and onMessage().
     *
     * @param id unique node identifier
     * @param x horizontal coordinate
     * @param y vertical coordinate
     * @param initialValue initial temperature reading
     * @param net network used for message communication
     * @param clock simulation clock
     * @param seed random seed for this node
     */
    public HybridNode(
            int id,
            double x,
            double y,
            double initialValue,
            Network net,
            SimClock clock,
            long seed) {

        // Initialize the inherited Push-Sum node.
        super(id, x, y, initialValue, net, clock, seed);
    }

    /**
     * Executes one hybrid gossip operation on every clock tick.
     * <p>
     * The node first:
     * <p>
     * 1. Checks whether its outstanding request has expired.
     * 2. Updates its estimate movement information.
     * 3. Determines which communication strategy to use.
     * <p>
     * If Pairwise Averaging is appropriate and a neighbor
     * is available, it starts a pairwise exchange.
     * <p>
     * Otherwise, it performs Push-Sum.
     * <p>
     * If another pairwise request is already pending,
     * the node continues performing Push-Sum instead.
     */
    @Override
    protected void onTick() {

        // Check whether an outstanding pairwise request
        // has exceeded its timeout deadline.
        this.expirePending();

        // Update the estimate, velocity, and acceleration.
        this.trackMotion();

        // Use Pairwise Averaging only when:
        //
        // 1. There is no outstanding request.
        // 2. The current acceleration suggests that the
        //    estimate is still changing significantly.
        // 3. A neighbor is available and a request is sent.
        if (!this.pending && this.wantsPairwise() && this.startPairwise()) {

            // Record that this tick used Pairwise Averaging.
            PAIRWISE_TICKS.increment();

        } else {

            // Otherwise, select Push-Sum.
            PUSH_TICKS.increment();

            // Execute the inherited Push-Sum operation.
            //
            // This also inherits the take-back mechanism:
            // if the Share message fails, the mass is restored.
            super.onTick();
        }
    }

    /**
     * Tracks the movement of this node's estimate.
     * <p>
     * Three quantities are calculated:
     * <p>
     * 1. Estimate:
     *    Current value of s / w.
     * <p>
     * 2. Velocity:
     *    Difference between the current and previous estimates.
     * <p>
     * 3. Acceleration:
     *    Difference between the current and previous velocities.
     * <p>
     * The absolute acceleration is smoothed using an
     * exponential moving average.
     * <p>
     * This provides an indication of whether the node's
     * estimate is still changing significantly.
     */
    private void trackMotion() {

        // Retrieve the current estimate, calculated as s / w.
        double est = this.estimate();

        // Only calculate velocity if a previous estimate exists.
        if (!Double.isNaN(this.lastEstimate)) {

            // Calculate the change in estimate since the
            // previous clock tick.
            double velocity = est - this.lastEstimate;

            // Acceleration requires two velocity measurements.
            if (!Double.isNaN(this.lastVelocity)) {

                // Calculate the absolute change in velocity.
                //
                // Absolute value means both positive and
                // negative acceleration are treated equally.
                double accel = Math.abs(velocity - this.lastVelocity);

                // Update the exponentially smoothed acceleration.
                //
                // First valid measurement initializes the value.
                // Later measurements combine the old smoothed
                // acceleration with the newest acceleration.
                this.smoothedAccel = Double.isNaN(this.smoothedAccel)
                        ? accel
                        : (1 - SMOOTHING) * this.smoothedAccel
                        + SMOOTHING * accel;
            }

            // Save the current velocity for the next tick.
            this.lastVelocity = velocity;
        }

        // Save the current estimate for the next tick.
        this.lastEstimate = est;
    }

    /**
     * Determines whether the node should use Pairwise Averaging.
     * <p>
     * Pairwise Averaging is preferred when:
     * <p>
     * - There is insufficient acceleration history.
     * - The smoothed absolute acceleration exceeds THRESHOLD.
     * <p>
     * Otherwise, Push-Sum is preferred.
     *
     * @return true if Pairwise Averaging should be attempted
     */
    private boolean wantsPairwise() {

        // NaN means insufficient history is available.
        // In that case, prefer Pairwise Averaging.
        //
        // Otherwise, compare the smoothed acceleration
        // against the configured threshold.
        return Double.isNaN(this.smoothedAccel)
                || this.smoothedAccel > THRESHOLD;
    }

    /**
     * Starts a pairwise averaging exchange with a randomly
     * selected neighbor.
     * <p>
     * The node sends its current sum and weight to the neighbor
     * using a PairRequest message.
     * <p>
     * The receiving node will compare its own mass with the
     * values contained in the request.
     * <p>
     * The receiver then calculates the changes that both
     * nodes must apply and sends them back in a PairReply.
     * <p>
     * The initiator does not immediately modify its mass.
     * It waits for the response before applying the returned
     * changes.
     *
     * @return true if a PairRequest was successfully attempted
     */
    private boolean startPairwise() {

        // Randomly select a neighbor.
        int target = pickNeighbor();

        // If there are no available neighbors, the pairwise
        // operation cannot proceed.
        if (target < 0) return false;

        // Retrieve the current sum and weight.
        Mass m = mass();

        // Mark this node as waiting for a pairwise response.
        this.pending = true;

        // Remember which neighbor received the request.
        this.pendingTarget = target;

        // Generate a new sequence number.
        //
        // This helps identify which reply belongs to
        // which outstanding request.
        this.pendingSeq = ++this.seqCounter;

        // Calculate the timeout deadline.
        //
        // The node gives the receiver ten mean clock ticks
        // to respond.
        this.deadline = System.nanoTime()
                + TIMEOUT_TICKS * this.clock.meanTickNanos();

        // Send the PairRequest message.
        //
        // The message contains:
        // id = sender ID
        // pendingSeq = request sequence number
        // m.s() = sender's current sum
        // m.w() = sender's current weight
        //
        // A failed send is handled by the timeout mechanism.
        boolean sent = this.net.send(
                target,
                new Message.PairRequest(
                        this.id,
                        this.pendingSeq,
                        m.s(),
                        m.w()
                )
        );

        if (!sent && this.detectsFailedSends()) this.pending = false;

        // A request was attempted.
        return true;
    }

    /**
     * Checks whether an outstanding pairwise request
     * has exceeded its deadline.
     * <p>
     * If the deadline has passed, the node stops waiting
     * for that particular request.
     * <p>
     * IMPORTANT:
     * <p>
     * Expiring a request does not cancel the request at
     * the receiving node.
     * <p>
     * A late PairReply can still arrive, and its mass changes
     * must still be applied because the responder has already
     * modified its own mass.
     */
    private void expirePending() {

        // Check whether a request is outstanding and
        // whether its deadline has passed.
        if (this.pending && System.nanoTime() > this.deadline) {

            // Stop waiting for the response.
            this.pending = false;
        }
    }

    /**
     * Processes incoming messages.
     * <p>
     * The hybrid algorithm handles three cases:
     * <p>
     * 1. PairRequest:
     *    Another node wants to perform pairwise averaging
     *    with this node.
     * <p>
     * 2. PairReply:
     *    Another node is returning the mass changes that
     *    this node must apply.
     * <p>
     * 3. Other messages:
     *    Delegates processing to PushSumTakeBackNode.
     *    This handles ordinary Push-Sum Share messages.
     *
     * @param m incoming message
     */
    @Override
    protected void onMessage(Message m) {

        // Check whether the current pairwise request has expired.
        this.expirePending();

        // Pattern matching identifies the incoming message type
        // and extracts its fields.
        switch (m) {

            // -------------------------------------------------
            // CASE 1: RECEIVE A PAIR REQUEST
            // -------------------------------------------------
            case Message.PairRequest(
                    int from,
                    int seq,
                    double theirS,
                    double theirW
            ) -> {

                // Retrieve this node's current sum and weight.
                Mass cur = mass();

                // Calculate the amount of sum that the
                // initiator must add to its own mass.
                //
                // Formula:
                // ds = (receiver sum - initiator sum) / 2
                //
                // A positive ds means the initiator receives
                // additional sum.
                // A negative ds means the initiator subtracts sum.
                double ds = (cur.s() - theirS) / 2;

                // Calculate the corresponding weight change.
                //
                // Formula:
                // dw = (receiver weight - initiator weight) / 2
                double dw = (cur.w() - theirW) / 2;

                // Update the receiver's own mass.
                //
                // The receiver applies the opposite changes:
                //
                // new receiver sum = old sum - ds
                // new receiver weight = old weight - dw
                //
                // This ensures that the receiver and initiator
                // have equalized their respective s and w values
                // at the time of this calculation, assuming the
                // initiator's values have not changed.
                this.setMass(
                        cur.s() - ds,
                        cur.w() - dw
                );

                // Send the calculated changes back to
                // the initiating node.
                //
                // The initiator will add ds and dw when
                // it receives this PairReply.
                //
                // The receiver has already applied the
                // opposite changes locally.
                Message.PairReply reply = new Message.PairReply(this.id, seq, ds, dw);

                // If the message failed to send, perform a refund.
                if (!this.net.send(from, reply) && this.detectsFailedSends()) {
                    this.net.refund(reply);
                    this.setMass(cur.s(), cur.w());
                }
            }

            // -------------------------------------------------
            // CASE 2: RECEIVE A PAIR REPLY
            // -------------------------------------------------
            case Message.PairReply(
                    int from,
                    int seq,
                    double ds,
                    double dw
            ) -> {

                // Retrieve this node's current mass.
                //
                // Note that the node may have performed
                // additional Push-Sum operations while
                // waiting for this reply.
                Mass cur = mass();

                // Apply the changes returned by the responder.
                //
                // The responder has already changed its own mass
                // by subtracting ds and dw.
                //
                // Therefore, the initiator must add the same
                // quantities to preserve total mass.
                //
                // IMPORTANT:
                // Apply the reply even if the request timed out.
                // The responder may already have changed its mass.
                this.setMass(
                        cur.s() + ds,
                        cur.w() + dw
                );

                // Clear the pending flag only if this reply
                // matches the outstanding request.
                //
                // Both the sender ID and sequence number must match.
                //
                // A late reply from an older request still
                // updates the mass, but does not clear a newer
                // outstanding request.
                if (this.pending
                        && from == this.pendingTarget
                        && seq == this.pendingSeq) {

                    this.pending = false;
                }
            }

            // -------------------------------------------------
            // CASE 3: OTHER MESSAGE TYPES
            // -------------------------------------------------
            default ->
                // Delegate all other messages to the parent class.
                //
                // PushSumTakeBackNode inherits Share handling
                // from PushSumNode.
                //
                // Consequently, incoming Share messages are
                // added to this node's sum and weight.
                //
                // Other unsupported message types are ignored
                // by the inherited implementation.
                super.onMessage(m);

        }
    }

    protected boolean detectsFailedSends() {
        return true;
    }
}
