package edu.sjsu.cs262.gossip.churn;

import edu.sjsu.cs262.gossip.config.ExperimentConfig;
import edu.sjsu.cs262.gossip.data.TemperatureField;
import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.node.GossipNode;
import edu.sjsu.cs262.gossip.node.NodeFactory;

import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Controls node churn in the gossip network by randomly simulating
 * node crashes and new node arrivals.
 * <p>
 * Churn events follow a Poisson process, where cfg.churnRate()
 * specifies the expected number of events per second for the entire network.
 * <p>
 * Each event has an equal probability of being a crash or a join.
 * Therefore, the expected crash rate and join rate are both
 * approximately half of the configured churn rate.
 * <p>
 * When the number of alive nodes reaches MIN_ALIVE, all subsequent
 * churn events become join events to prevent the network from
 * shrinking below the minimum population.
 * <p>
 * Crash behavior:
 * - A randomly selected alive node crashes.
 * - The crashed node is not immediately removed from neighbor lists.
 * - After DETECTION_TICKS mean ticks, its surviving neighbors
 *   remove it from their neighbor lists.
 * - Any push-sum mass held by the crashed node is lost.
 * <p>
 * Join behavior:
 * - A new node is created at a random position.
 * - It receives an initial reading from the temperature field.
 * - It connects to all alive nodes within communication radius R.
 * - Connections are made symmetric by updating both nodes' neighbor lists.
 * <p>
 * All churn operations execute on a single scheduler thread.
 * This ensures that the churn controller is the only writer of
 * neighbor lists during its operations.
 * <p>
 * The node list is shared with the Monitor and must be a
 * CopyOnWriteArrayList to support concurrent access.
 */
public final class ChurnController implements AutoCloseable {

    // Number of mean ticks to wait before neighbors detect a crashed node.
    private static final int DETECTION_TICKS = 50;

    // Minimum number of alive nodes that the network should maintain.
    private static final int MIN_ALIVE = 2;

    // Experiment configuration containing parameters such as churn rate,
    // random seed, network size, communication radius, and mean tick duration.
    private final ExperimentConfig cfg;

    // Shared list containing all nodes, including nodes that have crashed.
    // This list must be a CopyOnWriteArrayList because other components,
    // such as the Monitor, may read it concurrently.
    private final List<GossipNode> nodes;

    // Network object responsible for registering nodes and retrieving
    // nodes by their IDs.
    private final Network net;

    // Factory responsible for constructing new GossipNode instances.
    private final NodeFactory factory;

    // Random number generator used exclusively for churn-related decisions.
    // A separate random stream helps keep experiments reproducible.
    private final SplittableRandom rng;

    // Detection delay converted from mean ticks into nanoseconds.
    private final long detectionNanos;

    // ID assigned to the next node that joins the network.
    // Existing nodes initially have IDs from 0 to nodes.size() - 1.
    private int nextId;

    // Single-threaded scheduler that executes crash events, join events,
    // and delayed cleanup operations.
    // Using one thread ensures sequential modifications by this controller.
    private final ScheduledExecutorService exec =
            Executors.newSingleThreadScheduledExecutor(
                    r -> Thread.ofPlatform()
                            .daemon()
                            .name("churn")
                            .unstarted(r));

    /**
     * Constructs a ChurnController and initializes its dependencies.
     *
     * @param cfg experiment configuration containing churn parameters
     * @param nodes shared list containing all gossip nodes
     * @param net network used to register and retrieve nodes
     * @param factory factory used to create new gossip nodes
     *
     * @throws IllegalArgumentException if the configured churn rate
     *                                  is zero or negative
     */
    public ChurnController(
            ExperimentConfig cfg,
            List<GossipNode> nodes,
            Network net,
            NodeFactory factory) {

        // Churn requires a positive event rate.
        if (cfg.churnRate() <= 0)
            throw new IllegalArgumentException("churnRate must be > 0");

        // Store the provided experiment dependencies.
        this.cfg = cfg;
        this.nodes = nodes;
        this.net = net;
        this.factory = factory;

        // Initialize a separate random stream for churn events.
        // XOR with a constant produces a different seed from other
        // random-number generators used in the experiment.
        this.rng = new SplittableRandom(
                cfg.seed() ^ 0x2545F4914F6CDD1DL);

        // Convert the failure detection delay from ticks to nanoseconds.
        this.detectionNanos =
                DETECTION_TICKS * cfg.meanTick().toNanos();

        // Assign the next available ID after all initially created nodes.
        this.nextId = nodes.size();
    }

    /**
     * Starts the churn process.
     * <p>
     * Schedules the first churn event after a randomly generated delay.
     * Subsequent events are scheduled automatically after each event fires.
     */
    public void start() {
        // Schedule the first crash or join event.
        this.scheduleNext();
    }

    /**
     * Stops the churn controller and shuts down its scheduler.
     * <p>
     * Waits up to one second for the scheduler to terminate.
     * This helps ensure that an ongoing join operation finishes
     * before the experiment proceeds with shutting down its nodes.
     */
    @Override
    public void close() {

        // Request immediate shutdown of the scheduler.
        this.exec.shutdownNow();

        try {
            final int TIMEOUT_SECONDS = 1;

            // Wait for the scheduler to terminate.
            boolean terminated =
                    this.exec.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS);

            // Report a warning if the scheduler does not terminate in time.
            if (!terminated) {
                System.err.println(
                        "Executor did not terminate within " + TIMEOUT_SECONDS + " second(s)");
            }

        } catch (InterruptedException e) {

            // Restore the interrupted status of the current thread.
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Schedules the next churn event using an exponential distribution.
     * <p>
     * The time between events follows an exponential distribution,
     * which produces a Poisson process with the configured churn rate.
     * <p>
     * Formula:
     * <p>
     * T = -ln(1 - U) / lambda
     * <p>
     * Where:
     * T      = time until the next event
     * U      = uniformly distributed random value between 0 and 1
     * lambda = configured churn rate in events per second
     * <p>
     * The resulting delay is converted into nanoseconds because
     * the scheduler uses nanosecond time units.
     */
    private void scheduleNext() {

        // Generate a random delay using the inverse exponential
        // cumulative distribution function.
        long delayNanos = (long)
                (-Math.log(1.0 - this.rng.nextDouble())
                        / this.cfg.churnRate() * 1e9);

        try {

            // Schedule the fire() method to execute after the random delay.
            this.exec.schedule(
                    this::fire,
                    delayNanos,
                    TimeUnit.NANOSECONDS);

        } catch (RejectedExecutionException closed) {

            // If the scheduler has already been shut down,
            // ignore the exception and stop scheduling new events.
        }
    }

    /**
     * Executes one churn event.
     * <p>
     * First, collects all currently alive nodes.
     * Then randomly decides whether to crash an existing node
     * or introduce a new node.
     * <p>
     * If the network has reached the minimum alive population,
     * a join event is performed instead of a crash.
     * <p>
     * After processing the event, schedules the next churn event.
     */
    private void fire() {

        try {

            // Collect only nodes that are currently alive.
            // Crashed nodes remain in the main node list but are excluded.
            List<GossipNode> alive = this.nodes.stream()
                    .filter(GossipNode::isAlive)
                    .toList();

            // If more than MIN_ALIVE nodes exist and the random
            // boolean is true, perform a crash event.
            if (alive.size() > MIN_ALIVE && this.rng.nextBoolean()) {

                // Select one alive node randomly and crash it.
                this.crash(alive.get(this.rng.nextInt(alive.size())));

            } else {

                // Otherwise, create a new node and add it to the network.
                this.join(alive);
            }

        } catch (RuntimeException e) {

            // Report an error if the current churn event fails.
            System.err.println(
                    "ChurnController: event failed: " + e);

        } finally {

            // Schedule another event regardless of whether
            // the current event succeeded or failed.
            this.scheduleNext();
        }
    }

    /**
     * Simulates the crash of an existing gossip node.
     * <p>
     * The victim is marked as crashed immediately.
     * However, its neighbors do not remove it immediately.
     * Instead, cleanup is scheduled after the configured detection delay.
     *
     * @param victim the node selected to crash
     */
    private void crash(GossipNode victim) {

        // Mark the selected node as crashed.
        // The node stops participating in gossip communication.
        victim.crash();

        // Schedule neighbor cleanup after the failure detection delay.
        // This simulates the time required for other nodes to detect
        // that the crashed node is no longer available.
        this.exec.schedule(
                () -> prune(victim),
                this.detectionNanos,
                TimeUnit.NANOSECONDS);
    }

    /**
     * Removes a crashed node from the neighbor lists of its
     * surviving neighbors.
     * <p>
     * The method examines every neighbor of the crashed node.
     * If a neighbor is still alive, the crashed node's ID is
     * removed from that neighbor's list.
     * <p>
     * This simulates failure detection and network topology updates.
     *
     * @param victim the crashed node that must be removed
     *               from surviving neighbors' lists
     */
    private void prune(GossipNode victim) {

        // Iterate through all nodes that were neighbors of the victim.
        for (int id : victim.neighbors()) {

            // Retrieve the neighbor using its ID.
            GossipNode nb = net.node(id);

            // Only modify neighbors that still exist and are alive.
            if (nb != null && nb.isAlive()) {

                // Read the neighbor's current neighbor list.
                // Remove the crashed node's ID using a stream filter.
                // Convert the filtered result back into an integer array.
                nb.setNeighbors(
                        Arrays.stream(nb.neighbors())
                                .filter(i -> i != victim.id)
                                .toArray());
            }
        }
    }

    /**
     * Creates and adds a new node to the gossip network.
     * <p>
     * The new node receives:
     * - A unique ID.
     * - A random position in the simulation area.
     * - An initial temperature reading from the temperature field.
     * <p>
     * It then connects to every currently alive node within
     * the configured communication radius R.
     * <p>
     * Both sides of each connection are updated to maintain
     * a symmetric, undirected network topology.
     *
     * @param alive list of nodes that are currently alive
     */
    private void join(List<GossipNode> alive) {

        // Assign a unique ID to the new node.
        // Increment nextId so the next joining node gets a different ID.
        int id = this.nextId++;

        // Generate random X and Y coordinates within the simulation area.
        // Both coordinates are between 0 (inclusive) and L (exclusive).
        double x = this.rng.nextDouble(this.cfg.L());
        double y = this.rng.nextDouble(this.cfg.L());

        // Create a new gossip node using the factory.
        // The node receives an initial temperature reading based on
        // its X-coordinate and the experiment's temperature field.
        GossipNode node = this.factory.create(
                id,
                x,
                y,
                TemperatureField.reading(this.cfg, x, this.rng));

        // Calculate the square of the communication radius.
        // This avoids repeatedly calculating square roots when
        // checking the distance between nodes.
        double r2 = this.cfg.R() * this.cfg.R();

        // Find all currently alive nodes within communication radius R.
        // Euclidean distance squared is compared with R squared:
        //
        // (x1 - x2)^2 + (y1 - y2)^2 <= R^2
        //
        // Only the IDs of nearby nodes are collected.
        int[] near = alive.stream()
                .filter(o ->
                        (o.x - x) * (o.x - x)
                                + (o.y - y) * (o.y - y) <= r2)
                .mapToInt(o -> o.id)
                .toArray();

        // Register the new node in the network.
        // This allows other components to retrieve it by its ID.
        this.net.register(node);

        // Add the new node to the shared node list.
        // The Monitor can now include it in future measurements.
        this.nodes.add(node);

        // Assign the nearby nodes as the new node's initial neighbors.
        node.setNeighbors(near);

        // Start the new node's gossip process.
        // It can now participate in communication with its neighbors.
        node.start();

        // Update the existing neighbors to include the new node.
        // This ensures that connections are symmetric:
        // if node X considers node Y a neighbor,
        // node Y also considers node X a neighbor.
        for (int nid : near) {

            // Retrieve an existing neighbor from the network.
            GossipNode nb = net.node(nid);

            // Get the neighbor's current neighbor list.
            int[] old = nb.neighbors();

            // Create a larger array with one additional position.
            int[] grown = Arrays.copyOf(old, old.length + 1);

            // Add the new node's ID to the end of the neighbor list.
            grown[old.length] = id;

            // Update the existing neighbor's list with the new connection.
            nb.setNeighbors(grown);
        }
    }
}
