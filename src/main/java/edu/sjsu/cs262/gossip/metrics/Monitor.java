package edu.sjsu.cs262.gossip.metrics;

import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.node.GossipNode;

import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Monitors the gossip network at regular time intervals.
 * <p>
 * Collects statistics from all currently alive nodes and writes
 * the results into a CSV file.
 * <p>
 * Measurements include:
 * - Elapsed experiment time.
 * - Number of messages sent.
 * - Number of alive nodes.
 * - Number of connected components.
 * - Root-mean-squared estimation error.
 * - Maximum estimation error.
 * - Estimation bias.
 * - Total push-sum mass and weight.
 * <p>
 * A separate scheduler thread performs monitoring so that
 * sampling does not block the gossip nodes.
 * <p>
 * The nodes collection must support concurrent iteration because
 * ChurnController may add nodes while monitoring is running.
 */
public final class Monitor implements AutoCloseable {

    /**
     * Represents one monitoring measurement of the network.
     * <p>
     * Each Sample object corresponds to one CSV row.
     *
     * @param tSec elapsed wall-clock time in seconds
     * @param tUnits elapsed time in mean node tick units
     * @param messages total number of messages sent
     * @param alive number of currently alive nodes
     * @param components number of connected components
     * @param rmsError root-mean-squared error relative to original true mean
     * @param maxError maximum absolute estimation error
     * @param rmsErrorSurvivors RMS error relative to surviving nodes' initial mean
     * @param bias average estimate minus original true mean
     * @param biasSurvivors average estimate minus surviving nodes' initial mean
     * @param totalS total push-sum mass across alive nodes
     * @param totalW total push-sum weight across alive nodes
     */
    public record Sample(
            double tSec,
            double tUnits,
            long messages,
            int alive,
            int components,
            double rmsError,
            double maxError,
            double rmsErrorSurvivors,
            double bias,
            double biasSurvivors,
            double totalS,
            double totalW) {
    }

    // Collection containing all gossip nodes, including crashed nodes.
    // Only alive nodes are included in monitoring calculations.
    // Must support concurrent iteration because churn can add nodes.
    private final Collection<GossipNode> nodes;

    // Network reference used to retrieve communication statistics,
    // such as the total number of messages sent.
    private final Network net;

    // Original true average temperature calculated at the beginning
    // of the experiment. Used as the reference for estimation errors.
    private final double trueMean;

    // Time interval between consecutive monitoring samples.
    private final Duration interval;

    // CSV writer responsible for saving Sample records.
    private final CsvWriter<Sample> out;

    // Single-threaded scheduler that periodically executes record().
    // Runs independently of the gossip node threads.
    private final ScheduledExecutorService exec =
            Executors.newSingleThreadScheduledExecutor(
                    r -> Thread.ofPlatform()
                            .daemon()
                            .name("monitor")
                            .unstarted(r));

    // Stores the most recently collected sample.
    // volatile ensures changes are visible to other threads.
    private volatile Sample last;

    // System.nanoTime() value recorded when monitoring starts.
    // Used to calculate elapsed experiment time.
    private long t0;

    // Average node tick duration converted into seconds.
    // Used to express elapsed time in normalized tick units.
    private final double tickSec;

    /**
     * Constructs a Monitor and initializes its dependencies.
     *
     * @param nodes collection containing gossip nodes
     * @param net network used to retrieve message statistics
     * @param trueMean original true average temperature
     * @param meanTick average time between node ticks
     * @param interval time between monitoring samples
     * @param out CSV writer used to save monitoring results
     */
    public Monitor(
            Collection<GossipNode> nodes,
            Network net,
            double trueMean,
            Duration meanTick,
            Duration interval,
            CsvWriter<Sample> out) {

        // Store the collection of nodes being monitored.
        this.nodes = nodes;

        // Store the network reference for communication statistics.
        this.net = net;

        // Store the original true average temperature.
        this.trueMean = trueMean;

        // Convert the average node tick duration from nanoseconds
        // into seconds. Example: 50 milliseconds = 0.05 seconds.
        this.tickSec = meanTick.toNanos() / 1e9;

        // Store the monitoring interval.
        this.interval = interval;

        // Store the CSV writer.
        this.out = out;
    }

    /**
     * Starts periodic network monitoring.
     * <p>
     * Records the experiment start time and schedules record()
     * to execute immediately, followed by executions at fixed intervals.
     */
    public void start() {

        // Record the starting time using a monotonic clock.
        this.t0 = System.nanoTime();

        // Schedule record() to execute immediately (initial delay = 0).
        // Subsequent executions occur at the configured fixed interval.
        this.exec.scheduleAtFixedRate(
                this::record,
                0,
                this.interval.toMillis(),
                TimeUnit.MILLISECONDS);
    }

    /**
     * Returns the most recently collected monitoring sample.
     *
     * @return latest Sample object, or null before the first sample
     */
    public Sample last() {

        // Return the most recent sample.
        return this.last;
    }

    /**
     * Stops periodic monitoring and takes one final sample.
     * <p>
     * Waits up to five seconds for the scheduler to terminate.
     *
     * @throws InterruptedException if the waiting thread is interrupted
     */
    @Override
    public void close() throws InterruptedException {

        // Stop accepting new scheduled monitoring tasks.
        // Previously scheduled tasks are allowed to finish.
        this.exec.shutdown();

        final int SHUTDOWN_SECONDS = 5;

        // Wait up to five seconds for the scheduler to terminate.
        boolean terminated =
                this.exec.awaitTermination(SHUTDOWN_SECONDS, TimeUnit.SECONDS);

        // Report a warning if the scheduler does not terminate in time.
        if (!terminated) {
            System.err.println(
                    "Executor did not terminate within " + SHUTDOWN_SECONDS + " seconds");
        }

        // Take one final sample to capture the experiment's ending state.
        this.record();
    }

    /**
     * Collects one network sample and writes it to the CSV file.
     * <p>
     * Calls sample() to calculate statistics, updates the last field,
     * and writes the result using CsvWriter.
     * <p>
     * Exceptions are caught to prevent a failed sample from
     * terminating future scheduled executions.
     */
    private void record() {

        try {

            // Calculate the current network statistics.
            Sample s = this.sample();

            // Update the most recently collected sample.
            this.last = s;

            // Write the sample as a new CSV row.
            this.out.write(s);

        } catch (IOException | RuntimeException e) {

            // Report monitoring errors.
            // Catching exceptions prevents the scheduled task
            // from silently stopping after a failed sample.
            System.err.println(
                    "Monitor: sample failed: " + e);
        }
    }


    /**
     * Calculates the current statistical state of the gossip network.
     * <p>
     * The method:
     * 1. Calculates elapsed experiment time.
     * 2. Retrieves the total number of messages sent.
     * 3. Collects all currently alive nodes.
     * 4. Extracts each node's current estimate.
     * 5. Calculates estimation errors and biases.
     * 6. Calculates total push-sum mass and weight.
     * 7. Counts connected components among alive nodes.
     * <p>
     * If no nodes are alive, returns a Sample containing NaN
     * for undefined estimation metrics.
     *
     * @return Sample containing the current network statistics
     */
    private Sample sample() {

        // Calculate elapsed wall-clock time in seconds.
        // Divide elapsed nanoseconds by 1 billion to convert to seconds.
        double t = (System.nanoTime() - this.t0) / 1e9;

        // Convert elapsed time into mean node tick units.
        //
        // Example:
        // elapsed time = 1 second
        // mean tick = 0.05 seconds
        // tUnits = 1 / 0.05 = 20 ticks
        double tUnits = t / this.tickSec;

        // Retrieve the cumulative number of messages sent.
        long msgs = this.net.stats().sent();

        // Collect only currently alive nodes.
        // Crashed nodes are excluded from the measurements.
        List<GossipNode> alive = this.nodes.stream()
                .filter(GossipNode::isAlive)
                .toList();

        // Get the number of currently alive nodes.
        int k = alive.size();

        // Handle the case where no nodes are alive.
        if (k == 0) {

            // Estimation metrics are undefined when the network
            // contains no alive nodes, so return Double.NaN.
            return new Sample(
                    t, tUnits, msgs, 0, 0,
                    Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, Double.NaN, 0, 0);
        }

        // Array containing the current estimate of every alive node.
        double[] est = new double[k];

        // Initialize variables used to accumulate network statistics.
        double sumEst = 0;   // Sum of current node estimates.
        double sumInit = 0;  // Sum of surviving nodes' initial readings.
        double totS = 0;     // Total push-sum mass.
        double totW = 0;     // Total push-sum weight.

        // Process every currently alive node.
        for (int i = 0; i < k; i++) {

            // Retrieve the current node.
            GossipNode node = alive.get(i);

            // Get one atomic snapshot of the node's push-sum mass.
            // This contains both s (sum) and w (weight).
            GossipNode.Mass m = node.mass();

            // Calculate the node's current push-sum estimate.
            //
            // estimate = s / w
            est[i] = m.s() / m.w();

            // Accumulate current estimates across all alive nodes.
            sumEst += est[i];

            // Accumulate original readings of surviving nodes.
            sumInit += node.initial;

            // Accumulate total push-sum mass and weight.
            totS += m.s();
            totW += m.w();
        }

        // Calculate the average initial reading of surviving nodes.
        // This can differ from trueMean because crashed nodes
        // are excluded from this calculation.
        double survivorsMean = sumInit / k;

        // Initialize error calculation variables.
        double sq = 0;       // Sum of squared errors against trueMean.
        double sqSurvive = 0;   // Sum of squared errors against survivorsMean.
        double max = 0;      // Maximum absolute error against trueMean.

        // Calculate estimation errors for every alive node.
        for (double e : est) {

            // Difference between current estimate and original true mean.
            double d = e - this.trueMean;

            // Difference between current estimate and survivors' initial mean.
            double ds = e - survivorsMean;

            // Accumulate squared errors for RMS calculations.
            sq += d * d;
            sqSurvive += ds * ds;

            // Update the maximum absolute estimation error.
            max = Math.max(max, Math.abs(d));
        }

        // Return the completed monitoring sample.
        return new Sample(

                // Elapsed time in seconds.
                t,

                // Elapsed time in mean node tick units.
                tUnits,

                // Total number of messages sent.
                msgs,

                // Number of alive nodes.
                k,

                // Number of connected components among alive nodes.
                countComponents(alive),

                // Root-mean-square error relative to original true mean.
                // RMS = sqrt(sum((estimate - trueMean)^2) / k)
                Math.sqrt(sq / k),

                // Maximum absolute estimation error.
                max,

                // RMS error relative to survivors' initial mean.
                Math.sqrt(sqSurvive / k),

                // Average current estimate minus original true mean.
                sumEst / k - this.trueMean,

                // Average current estimate minus survivors' initial mean.
                sumEst / k - survivorsMean,

                // Total push-sum mass across alive nodes.
                totS,

                // Total push-sum weight across alive nodes.
                totW
        );
    }

    /**
     * Counts the number of connected components among alive nodes.
     * <p>
     * Uses Breadth-First Search (BFS) to identify disconnected
     * groups of nodes in the network.
     * <p>
     * Links to dead or unknown nodes are ignored.
     * <p>
     * A connected component is a group of nodes where every node
     * can reach every other node through a sequence of neighbor links.
     *
     * @param alive list of currently alive nodes
     * @return number of connected components in the alive network
     */
    private static int countComponents(List<GossipNode> alive) {

        // Create a HashMap for fast lookup of alive nodes by ID.
        //
        // Key = node ID
        // Value = GossipNode object
        HashMap<Integer, GossipNode> byId = new HashMap<>();

        // Populate the lookup map with all alive nodes.
        for (GossipNode n : alive)
            byId.put(n.id, n);

        // Keep track of node IDs that have already been visited.
        // Prevents processing the same node multiple times.
        HashSet<Integer> seen = new HashSet<>();

        // Queue used by Breadth-First Search.
        // Nodes are added when discovered and removed when processed.
        Queue<GossipNode> queue = new ArrayDeque<>();

        // Tracks the total number of connected components.
        int comps = 0;

        // Examine every alive node.
        for (GossipNode start : alive) {

            // If the node has already been visited,
            // it belongs to a previously discovered component.
            if (!seen.add(start.id))
                continue;

            // An unvisited node indicates a new connected component.
            comps++;

            // Add the starting node to the BFS queue.
            queue.add(start);

            // Explore all nodes reachable from the starting node.
            while (!queue.isEmpty()) {

                // Remove the next node from the queue
                // and examine its neighbors.
                for (int nb : queue.poll().neighbors()) {

                    // Retrieve the neighbor from the alive-node map.
                    // If it is absent, the node is dead or unknown.
                    GossipNode o = byId.get(nb);

                    // If the neighbor exists and has not been visited,
                    // mark it as visited and add it to the BFS queue.
                    if (o != null && seen.add(nb))
                        queue.add(o);
                }
            }
        }

        // Return the total number of connected components.
        return comps;
    }
}
