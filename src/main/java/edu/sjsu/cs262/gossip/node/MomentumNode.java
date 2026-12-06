package edu.sjsu.cs262.gossip.node;

import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.sim.SimClock;

/**
 * Implements a momentum-inspired pairwise gossip algorithm.
 * <p>
 * This algorithm extends PairwiseNode and modifies its
 * averaging behavior by incorporating information about
 * previous value changes.
 * <p>
 * Unlike ordinary pairwise averaging, which assigns both
 * nodes the same average, this algorithm allows the two
 * nodes to move slightly beyond the average.
 * <p>
 * The goal is to potentially accelerate convergence by
 * using the direction in which nodes have been moving.
 * <p>
 * Important distinction:
 * <p>
 * This is an asynchronous, momentum-inspired adaptation.
 * It is NOT the original update protocol from Loizou and
 * Richtarik, which assumes a shared global iteration step.
 * <p>
 * Each node in this implementation has its own independent
 * clock and maintains its own previous change.
 * <p>
 * Mathematical update:
 * <p>
 * avg = (a + b) / 2
 * <p>
 * e = BETA * (lastChange_a - lastChange_b) / 2
 * <p>
 * new_a = avg + e
 * <p>
 * new_b = avg - e
 * <p>
 * Mass conservation:
 * <p>
 * new_a + new_b = a + b
 * <p>
 * Therefore, the exchange preserves the combined value
 * of both nodes, provided the corresponding Reply is delivered.
 * <p>
 * BETA controls the strength of the momentum adjustment.
 * <p>
 * BETA = 0 produces ordinary pairwise averaging.
 * <p>
 * A larger BETA produces a stronger adjustment and may
 * increase variance or destabilize convergence.
 *
 * @see PairwiseNode
 * @see GossipNode
 */
public class MomentumNode extends PairwiseNode {

    // Controls how strongly previous value changes influence
    // the next averaging exchange.
    //
    // BETA = 0.3 means that 30% of the difference between
    // the nodes' previous changes contributes to the
    // momentum adjustment, with the additional division by 2.
    private static final double BETA = Double.parseDouble(System.getProperty("momentum.beta", "0.3"));

    // Stores the signed change from this node's most recent exchange.
    //
    // Positive value: the node's value increased.
    // Negative value: the node's value decreased.
    // Zero: the node's value did not change.
    //
    // This variable is only accessed by the node's own thread,
    // so no synchronization is necessary.
    private double lastChange;

    private double previousChange;

    /**
     * Constructs a MomentumNode.
     * <p>
     * Initializes the node using the PairwiseNode constructor.
     * <p>
     * The inherited constructor initializes:
     * - Node ID.
     * - Node coordinates.
     * - Initial temperature reading.
     * - Network connection.
     * - Simulation clock.
     * - Random number generator.
     * <p>
     * The momentum variable initially has its default value of 0.
     *
     * @param id unique node identifier
     * @param x horizontal coordinate
     * @param y vertical coordinate
     * @param initialValue initial temperature reading
     * @param net network used for communication
     * @param clock simulation clock
     * @param seed random seed for the node
     */
    public MomentumNode(
            int id,
            double x,
            double y,
            double initialValue,
            Network net,
            SimClock clock,
            long seed) {

        // Reuse the PairwiseNode constructor.
        // This also initializes all inherited GossipNode state.
        super(id, x, y, initialValue, net, clock, seed);
    }

    /**
     * Returns this node's most recent value change.
     * <p>
     * PairwiseNode calls this method when creating a Request.
     * <p>
     * The returned momentum is included in the Request message
     * so that the receiving node can use it when calculating
     * the new values.
     *
     * @return most recent signed value change
     */
    @Override
    protected double momentum() {

        // Return the previous exchange's value change.
        return this.lastChange;
    }

    /**
     * Calculates the new values using the momentum-inspired rule.
     * <p>
     * The initiator and responder do not necessarily receive
     * the same new value.
     * <p>
     * Calculation:
     * <p>
     * avg = (initiatorValue + responderValue) / 2
     * <p>
     * e = BETA * (initiatorMomentum - lastChange) / 2
     * <p>
     * initiatorNew = avg + e
     * <p>
     * responderNew = avg - e
     * <p>
     * IMPORTANT:
     * <p>
     * initiatorMomentum comes from the Request message.
     * lastChange belongs to the responder.
     * <p>
     * The two resulting values always preserve the original
     * combined value:
     * <p>
     * initiatorNew + responderNew =
     * initiatorValue + responderValue
     *
     * @param initiatorValue initiator's current value
     * @param initiatorMomentum initiator's previous value change
     * @param responderValue responder's current value
     * @return new values for the initiator and responder
     */
    @Override
    protected Exchange exchange(
            double initiatorValue,
            double initiatorMomentum,
            double responderValue) {

        // Calculate the ordinary average of both nodes.
        double avg = (initiatorValue + responderValue) / 2;

        // Calculate the momentum adjustment.
        //
        // initiatorMomentum = initiator's previous change.
        // lastChange = responder's previous change.
        //
        // The difference determines the direction and
        // magnitude of the adjustment.
        double e = BETA * (initiatorMomentum - this.lastChange) / 2;

        // The initiator moves above the average by e.
        // The responder moves below the average by e.
        //
        // Adding and subtracting the same adjustment
        // preserves the combined value.
        return new Exchange(avg + e, avg - e);
    }

    /**
     * Updates this node's momentum after an exchange.
     * <p>
     * PairwiseNode calls this method whenever the node's
     * value changes.
     * <p>
     * The new momentum is calculated as:
     * <p>
     * lastChange = newValue - oldValue
     * <p>
     * This records both the direction and magnitude
     * of the most recent change.
     * <p>
     * The updated momentum will be used during the node's
     * next exchange.
     *
     * @param oldValue value before the exchange
     * @param newValue value after the exchange
     */
    @Override
    protected void onExchanged(double oldValue, double newValue) {

        // Store the signed difference between the new and old values.
        //
        // Positive = value increased.
        // Negative = value decreased.
        // Zero = value remained unchanged.
        this.previousChange = this.lastChange;

        this.lastChange = newValue - oldValue;
    }

    @Override
    protected void onReverted() {
        this.lastChange = this.previousChange;
    }
}
