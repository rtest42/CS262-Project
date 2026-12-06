package edu.sjsu.cs262.gossip.node;

import edu.sjsu.cs262.gossip.net.Message;
import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.sim.SimClock;

import java.util.SplittableRandom;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Base class for every gossip algorithm.
 * <p>
 * Provides common functionality shared by all gossip nodes:
 * - Node identification and geographical position.
 * - Initial temperature reading.
 * - Push-sum mass and weight.
 * - Neighbor management.
 * - Incoming message handling.
 * - Thread management and execution.
 * - Random neighbor selection.
 * <p>
 * Subclasses implement {@code onTick()} and {@code onMessage()} to define
 * their specific gossip algorithm.
 * <p>
 * Each node executes on its own virtual thread.
 * Its algorithm state is normally modified only by that thread,
 * avoiding the need for locks inside individual nodes.
 */
public abstract class GossipNode implements Runnable {

    /**
     * Represents the current sum and weight of a gossip node.
     * <p>
     * Push-Sum uses two values:
     * s = sum of information held by the node.
     * w = weight associated with that information.
     * <p>
     * The current estimate is calculated as s / w.
     * <p>
     * This record is immutable, so the Monitor can retrieve
     * a consistent snapshot of both values.
     *
     * @param s current sum
     * @param w current weight
     */
    public record Mass(double s, double w) {
    }

    // Unique identifier assigned to the node.
    // Used by Network to locate the node.
    public final int id;

    // Geographical position of the node in the simulation.
    // Used when determining which nodes are neighbors.
    public final double x, y;

    // Original temperature reading assigned to the node.
    // Never changes during the experiment.
    // Used by Monitor to calculate estimation errors.
    public final double initial;

    // Network used to send messages to other nodes.
    protected final Network net;

    // Random number generator dedicated to this node.
    // Its seed is derived from the experiment seed and node ID.
    protected final SplittableRandom rng;

    // Controls the timing of this node's clock ticks.
    protected final SimClock clock;

    // Thread-safe queue containing messages received by this node.
    // Other nodes place messages here using deliver().
    // This node processes them on its own execution thread.
    private final BlockingQueue<Message> inbox =
            new LinkedBlockingQueue<>();

    // Indicates whether the node is alive.
    // volatile makes updates visible across threads.
    private volatile boolean alive = true;

    // Current neighboring node IDs.
    // A new array replaces the old array whenever neighbors change.
    private volatile int[] neighbors = new int[0];

    // Current push-sum mass.
    // Replaced atomically with a new immutable Mass object.
    private volatile Mass mass;

    // Virtual thread executing this node's run() method.
    private volatile Thread thread;

    // Indicates whether the node has been stopped normally.
    private volatile boolean stopped;

    /**
     * Constructs a gossip node and initializes its state.
     *
     * @param id unique node ID
     * @param x horizontal coordinate
     * @param y vertical coordinate
     * @param initialValue initial temperature reading
     * @param net network communication object
     * @param clock simulation clock
     * @param seed random seed
     */
    protected GossipNode(
            int id,
            double x,
            double y,
            double initialValue,
            Network net,
            SimClock clock,
            long seed) {

        this.id = id;
        this.x = x;
        this.y = y;

        // Store references to shared simulation components.
        this.net = net;
        this.clock = clock;

        // Generate an independent random stream for this node.
        this.rng = new SplittableRandom(seed * 1_000_003L + id);

        // Preserve the original reading for future measurements.
        this.initial = initialValue;

        // Initialize mass:
        // s = initial temperature
        // w = 1
        // Therefore, initial estimate = s / w.
        this.mass = new Mass(initialValue, 1.0);
    }

    /**
     * Defines what the node does during a clock tick.
     * <p>
     * Each algorithm implements this method differently.
     * For example, Push-Sum selects a neighbor and sends
     * half of its current mass.
     */
    protected abstract void onTick();

    /**
     * Defines how the node processes an incoming message.
     * <p>
     * Subclasses implement the appropriate behavior for
     * each message type used by their gossip algorithm.
     *
     * @param m incoming message
     */
    protected abstract void onMessage(Message m);

    // ---------------------------------------------------------
    // NODE STATE
    // ---------------------------------------------------------

    /**
     * Returns the current mass snapshot.
     *
     * @return current sum and weight
     */
    public Mass mass() {
        return this.mass;
    }

    /**
     * Calculates the current node estimate.
     * <p>
     * estimate = s / w
     *
     * @return current estimate
     */
    public double estimate() {

        // Read the Mass object once to obtain a consistent pair.
        Mass m = this.mass;

        return m.s() / m.w();
    }

    /**
     * Updates the node's current mass.
     * <p>
     * Creates a new immutable Mass object instead of modifying
     * the existing object.
     *
     * @param s new sum
     * @param w new weight
     */
    protected void setMass(double s, double w) {

        // Replace the previous mass snapshot.
        this.mass = new Mass(s, w);
    }

    // ---------------------------------------------------------
    // LIFECYCLE AND NETWORK CONFIGURATION
    // ---------------------------------------------------------

    /**
     * Replaces the node's neighbor list.
     * <p>
     * Clones the supplied array to prevent the caller
     * from modifying the node's internal neighbor list.
     *
     * @param ids IDs of the new neighboring nodes
     */
    public void setNeighbors(int[] ids) {

        // Store a copy of the supplied neighbor array.
        this.neighbors = ids.clone();
    }

    /**
     * Returns the current neighbor list.
     * <p>
     * The returned array is a shared snapshot.
     * Callers must not modify it.
     *
     * @return array of neighboring node IDs
     */
    public int[] neighbors() {

        // Return the current neighbor snapshot.
        return this.neighbors;
    }

    /**
     * Checks whether the node is alive.
     *
     * @return true if alive, false otherwise
     */
    public boolean isAlive() {
        return this.alive;
    }

    /**
     * Delivers a message to this node.
     * <p>
     * The message is placed in the inbox.
     * The node's own thread will retrieve and process it.
     *
     * @param m incoming message
     */
    public void deliver(Message m) {

        // Add the message to the incoming message queue.
        boolean delivered = this.inbox.offer(m);

        // Report an error if the message cannot be queued.
        if (!delivered) {
            System.err.println(
                    "Message could not be delivered: inbox is full.");
        }
    }

    /**
     * Starts the node on its own virtual thread.
     * <p>
     * The virtual thread automatically executes run().
     */
    public void start() {

        // Create and start a virtual thread for this node.
        this.thread = Thread.ofVirtual()
                .name("node-" + id)
                .start(this);
    }

    /**
     * Simulates a node crash.
     * <p>
     * Marks the node as dead and interrupts its execution thread.
     * Its remaining mass is lost from the active network.
     */
    public void crash() {

        // Mark the node as no longer alive.
        this.alive = false;

        // Interrupt the thread if it has already been created.
        if (this.thread != null)
            this.thread.interrupt();
    }

    /**
     * Selects one neighboring node uniformly at random.
     * <p>
     * Every neighbor has an equal probability of selection.
     * <p>
     * Subclasses may override this method to implement
     * different neighbor-selection strategies.
     *
     * @return selected neighbor ID, or -1 if there are no neighbors
     */
    protected int pickNeighbor() {

        // Retrieve the current neighbor snapshot.
        int[] n = this.neighbors;

        // Return -1 if no neighbors exist.
        // Otherwise, select a random neighbor.
        return n.length == 0
                ? -1
                : n[this.rng.nextInt(n.length)];
    }

    // ---------------------------------------------------------
    // MAIN NODE EXECUTION LOOP
    // ---------------------------------------------------------

    /**
     * Main execution loop for the gossip node.
     * <p>
     * The node waits for incoming messages or its next scheduled
     * clock tick.
     * <p>
     * If a message arrives, onMessage() is called.
     * If the tick expires, onTick() is called.
     * <p>
     * The loop continues while the node is alive and not stopped.
     */
    @Override
    public final void run() {

        try {

            // Schedule the first node tick.
            long next = System.nanoTime()
                    + this.clock.nextDelayNanos(this.rng);

            // Continue executing while the node is active.
            while (this.alive && !this.stopped) {

                // Calculate the remaining time until the next tick.
                long wait = next - System.nanoTime();

                // Wait for an incoming message until the next tick.
                //
                // If the tick is already due, do not wait.
                Message m = wait > 0
                        ? this.inbox.poll(wait, TimeUnit.NANOSECONDS)
                        : null;

                // If a message arrives, process it.
                if (m != null) {

                    // Delegate processing to the algorithm subclass.
                    this.onMessage(m);

                } else {

                    // No message arrived before the tick expired.
                    // Execute the algorithm's tick operation.
                    this.onTick();

                    // Schedule the next tick.
                    next = System.nanoTime()
                            + this.clock.nextDelayNanos(rng);
                }
            }

        } catch (InterruptedException e) {

            // Restore the interrupted status.
            // This normally happens when crash() or stop() is called.
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Stops the node's execution thread.
     * <p>
     * Unlike crash(), this method does not mark the node as dead.
     * It is normally called when the experiment finishes.
     */
    public final void stop() {

        // Mark the node as stopped.
        this.stopped = true;

        // Retrieve the node's execution thread.
        Thread t = this.thread;

        // Interrupt the thread to wake it if it is waiting.
        if (t != null)
            t.interrupt();
    }

    /**
     * Waits for the node's thread to terminate.
     * <p>
     * The calling thread waits for up to two seconds.
     *
     * @throws InterruptedException if the waiting thread is interrupted
     */
    public void awaitStopped() throws InterruptedException {

        // Retrieve the node's execution thread.
        Thread t = this.thread;

        // Wait up to 2000 milliseconds for termination.
        if (t != null)
            t.join(2000);
    }

    /**
     * Calculates the mass currently waiting in the node's inbox.
     * <p>
     * Some messages may contain mass that has already been
     * removed from the sender but has not yet been processed
     * by the receiving node.
     * <p>
     * This method totals that pending mass for the final
     * conservation check.
     * <p>
     * It should only be called after the node's thread has stopped
     * and no additional messages can be delivered.
     * <p>
     * Message handling:
     * - Share: adds s and w.
     * - Reply: adds delta to s.
     * - PairReply: adds ds and dw.
     * - Other messages: contribute nothing.
     *
     * @return Mass containing the total pending sum and weight
     */
    public Mass pendingMass() {

        // Initialize accumulators for pending mass.
        double s = 0;
        double w = 0;

        // Examine every message that remains in the inbox.
        for (Message m : this.inbox) {

            // Determine the message type and extract its mass values.
            switch (m) {

                // Push-Sum Share contains both sum and weight.
                case Message.Share(int from, double ms, double mw) -> {
                    s += ms;
                    w += mw;
                }

                // Pairwise Reply contains a change in value.
                case Message.Reply(int from, int seq, double delta) ->
                        s += delta;

                // Hybrid PairReply contains changes in sum and weight.
                case Message.PairReply(int from, int seq, double ds, double dw) -> {
                    s += ds;
                    w += dw;
                }

                // Request, Busy, and PairRequest carry no
                // mass that should be included in this calculation.
                default -> {
                }
            }
        }

        // Return the total mass waiting to be processed.
        return new Mass(s, w);
    }
}
