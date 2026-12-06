package edu.sjsu.cs262.gossip.net;

import edu.sjsu.cs262.gossip.node.GossipNode;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;

/**
 * Manages communication between gossip nodes.
 * <p>
 * This class is the central communication layer of the gossip network.
 * Gossip nodes communicate with each other exclusively through this class.
 * <p>
 * Its responsibilities include:
 * <p>
 * - Registering and unregistering nodes.
 * - Finding nodes using their IDs.
 * - Delivering messages to destination nodes.
 * - Simulating random message loss.
 * - Detecting messages sent to dead or unknown nodes.
 * - Counting network traffic.
 * - Tracking push-sum mass and weight lost during transmission.
 * <p>
 * Centralizing communication ensures that every gossip algorithm
 * experiences the same network conditions and that communication
 * statistics are collected consistently.
 * <p>
 * Random message loss uses {@code ThreadLocalRandom}, meaning that loss
 * patterns are not reproducible using the experiment seed.
 */
public final class Network {

    /**
     * Snapshot of the network's communication statistics.
     * <p>
     * This record stores cumulative message counts and the total
     * push-sum mass and weight carried by dropped messages.
     *
     * @param sent total number of transmission attempts
     * @param lost number of messages dropped because of random loss
     * @param toDead number of messages sent to dead or unknown nodes
     * @param lostS total sum mass carried by dropped messages
     * @param lostW total weight carried by dropped messages
     */
    public record Stats(
            long sent,
            long lost,
            long toDead,
            double lostS,
            double lostW) {

        /**
         * Calculates the number of successfully delivered messages.
         * <p>
         * Every transmission attempt is classified as either:
         * - Randomly lost.
         * - Sent to a dead or unknown node.
         * - Successfully delivered.
         * <p>
         * Therefore:
         * <p>
         * delivered = sent - lost - toDead
         *
         * @return total number of successfully delivered messages
         */
        public long delivered() {

            // Subtract unsuccessful transmission attempts
            // from the total number of messages sent.
            return sent - lost - toDead;
        }
    }

    // Stores all registered gossip nodes using their unique IDs.
    //
    // Key   = node ID
    // Value = corresponding GossipNode object
    //
    // ConcurrentHashMap allows multiple threads to access and modify
    // the node registry safely.
    private final Map<Integer, GossipNode> nodes =
            new ConcurrentHashMap<>();

    // Probability that an individual message is randomly dropped.
    //
    // Example:
    // 0.1 means approximately 10% of messages are randomly lost.
    private final double lossProbability;

    // Counts the total number of transmission attempts.
    // LongAdder supports efficient updates from multiple threads.
    private final LongAdder sent = new LongAdder();

    // Counts messages dropped because of random network loss.
    private final LongAdder lost = new LongAdder();

    // Counts messages addressed to dead or unknown nodes.
    private final LongAdder toDead = new LongAdder();

    // Accumulates the sum (s) carried by dropped messages.
    // Used for push-sum mass conservation calculations.
    private final DoubleAdder lostS = new DoubleAdder();

    // Accumulates the weight (w) carried by dropped messages.
    // Used for push-sum weight conservation calculations.
    private final DoubleAdder lostW = new DoubleAdder();

    /**
     * Constructs a Network with the specified message loss probability.
     *
     * @param lossProbability probability that an individual message
     *                        will be randomly dropped
     */
    public Network(double lossProbability) {

        // Store the configured message loss probability.
        this.lossProbability = lossProbability;
    }

    /**
     * Registers a gossip node in the network.
     * <p>
     * Once registered, the node can be found by its ID and
     * can receive messages through the send() method.
     *
     * @param node gossip node to register
     */
    public void register(GossipNode node) {

        // Associate the node's ID with its GossipNode object.
        // If the ID already exists, the previous mapping is replaced.
        this.nodes.put(node.id, node);
    }

    /**
     * Removes a node from the network registry.
     * <p>
     * This is useful when a node permanently leaves the network
     * rather than simply crashing.
     * <p>
     * After removal, messages addressed to this node are treated
     * as messages sent to an unknown destination.
     *
     * @param id ID of the node to remove
     */
    public void unregister(int id) {

        // Remove the node associated with the specified ID.
        this.nodes.remove(id);
    }

    /**
     * Retrieves a registered node using its ID.
     * <p>
     * If no node with the specified ID exists, null is returned.
     *
     * @param id ID of the requested node
     * @return corresponding GossipNode, or null if it is not registered
     */
    public GossipNode node(int id) {

        // Look up and return the node from the concurrent registry.
        return this.nodes.get(id);
    }

    /**
     * Attempts to send a message to a destination node.
     * <p>
     * The method performs the following operations:
     * <p>
     * 1. Increments the total transmission counter.
     * 2. Checks whether random message loss occurs.
     * 3. Checks whether the destination node exists and is alive.
     * 4. Delivers the message if all checks succeed.
     * 5. Updates traffic and lost-mass statistics if delivery fails.
     * <p>
     * A message is considered successfully delivered when it reaches
     * the destination node's inbox.
     *
     * @param to ID of the destination node
     * @param m message being transmitted
     * @return true if delivered successfully, false otherwise
     */
    public boolean send(int to, Message m) {

        // Count every transmission attempt, regardless of whether
        // the message eventually reaches its destination.
        this.sent.increment();

        // Simulate random network message loss.
        //
        // nextDouble() generates a random value between 0.0 and 1.0.
        // If the generated value is below lossProbability,
        // the message is dropped.
        if (this.lossProbability > 0
                && ThreadLocalRandom.current().nextDouble()
                < this.lossProbability) {

            // Increment the random message loss counter.
            this.lost.increment();

            // Account for any push-sum mass carried by the dropped message.
            this.recordLostMass(m);

            // Transmission failed because of random network loss.
            return false;
        }

        // Retrieve the destination node from the network registry.
        GossipNode target = this.nodes.get(to);

        // Check whether the destination is missing or has crashed.
        if (target == null || !target.isAlive()) {

            // Increment the counter for messages sent to dead
            // or unknown destinations.
            this.toDead.increment();

            // Account for any mass carried by the undelivered message.
            this.recordLostMass(m);

            // Transmission failed because the destination was unavailable.
            return false;
        }

        // Deliver the message to the destination node's inbox.
        // The GossipNode is responsible for processing the message.
        target.deliver(m);

        // Message successfully reached the destination inbox.
        return true;
    }

    /**
     * Refunds the mass associated with a previously dropped message.
     * <p>
     * This method is specifically used by the Push-Sum algorithm.
     * <p>
     * If a Share message is dropped and the sender takes the
     * transferred mass back, that mass should no longer be
     * considered lost by the network.
     * <p>
     * The method subtracts the refunded sum and weight from
     * the accumulated lost-mass counters.
     *
     * @param m message whose mass is being refunded
     */
    public void refund(Message m) {

        // Pattern matching identifies the specific message type
        // and extracts its record components.
        switch (m) {

            case Message.Share(int from, double s, double w) -> {

                // Restore the lost sum component.
                lostS.add(-s);

                // Restore the lost weight component.
                lostW.add(-w);
            }
            case Message.Reply(int from, int seq, double delta) ->

                    // Restore the lost sum component.
                    lostS.add(-delta);

            case Message.PairReply(int from, int seq, double ds, double dw) -> {

                // Restore the lost sum component.
                lostS.add(-ds);

                // Restore the lost weight component.
                lostW.add(-dw);
            }

            // Ignore other messages because they are not subject to losing mass.
            default -> {

            }
        }
    }

    /**
     * Records the mass and weight carried by a dropped message.
     * <p>
     * Different message types carry different kinds of information.
     * Only messages that represent actual changes in push-sum mass
     * need to contribute to the lost-mass counters.
     * <p>
     * Message handling:
     * <p>
     * - Share: adds its sum and weight values.
     * - Reply: adds its delta to lostS.
     * - PairReply: adds ds and dw to lostS and lostW.
     * - Request, Busy, and PairRequest: do not add mass.
     *
     * @param m message that was dropped
     */
    private void recordLostMass(Message m) {

        // Pattern matching identifies the specific message type
        // and extracts its record components.
        switch (m) {

            // Push-Sum Share carries both sum and weight.
            case Message.Share(int from, double s, double w) -> {

                // Record the lost sum component.
                this.lostS.add(s);

                // Record the lost weight component.
                this.lostW.add(w);
            }

            // Pairwise Reply carries a change in the node's value.
            case Message.Reply(int from, int seq, double delta) ->

                // Record the value change as lost sum.
                // This accounts for the mass represented by the change.
                this.lostS.add(delta);

            // Hybrid PairReply carries changes in both sum and weight.
            case Message.PairReply(
                    int from, int seq, double ds, double dw) -> {

                // Record the lost sum change.
                this.lostS.add(ds);

                // Record the lost weight change.
                this.lostW.add(dw);
            }

            // Request, Busy, and PairRequest messages do not
            // represent transferred mass that should be counted here.
            default -> {
            }
        }
    }

    /**
     * Returns a snapshot of the network's current communication statistics.
     * <p>
     * Retrieves the cumulative counters for sent messages, lost messages,
     * messages sent to dead nodes, and lost push-sum mass and weight.
     * <p>
     * The returned Stats record provides a convenient way to inspect
     * network traffic and calculate successful message deliveries.
     *
     * @return snapshot of the current network statistics
     */
    public Stats stats() {

        // Retrieve the current accumulated counter values.
        //
        // sum() returns the current total maintained by each adder.
        // A snapshot is created rather than exposing the counters directly.
        return new Stats(
                this.sent.sum(),
                this.lost.sum(),
                this.toDead.sum(),
                this.lostS.sum(),
                this.lostW.sum());
    }
}
