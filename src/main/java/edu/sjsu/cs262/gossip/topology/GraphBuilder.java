
package edu.sjsu.cs262.gossip.topology;

import edu.sjsu.cs262.gossip.config.ExperimentConfig;

import java.util.SplittableRandom;
import java.util.stream.IntStream;

/**
 * Builds a Random Geometric Graph (RGG).
 * <p>
 * A Random Geometric Graph is a network where:
 * <p>
 * 1. Nodes are randomly placed in a two-dimensional square.
 * 2. Each node has an (x, y) coordinate.
 * 3. Two nodes become neighbors if the Euclidean distance
 *    between them is less than or equal to a specified radius R.
 * <p>
 * This class determines the initial network structure before
 * the gossip algorithms begin executing.
 * <p>
 * The random seed ensures that the same configuration and
 * attempt number produce the same network topology.
 */
public final class GraphBuilder {

    /**
     * Represents the generated network topology.
     * <p>
     * x[i]          = horizontal position of node i
     * y[i]          = vertical position of node i
     * neighbors[i]  = IDs of all nodes connected to node i
     * <p>
     * Links are symmetric:
     * If node A is a neighbor of node B, then node B
     * must also be a neighbor of node A.
     *
     * @param x         horizontal coordinates of nodes
     * @param y         vertical coordinates of nodes
     * @param neighbors adjacency lists containing neighboring node IDs
     */
    public record Graph(double[] x, double[] y, int[][] neighbors) {

        /**
         * Returns the number of nodes in the graph.
         * <p>
         * The number of nodes is determined by the length
         * of the coordinate array.
         *
         * @return total number of nodes
         */
        public int size() {
            return this.x.length;
        }
    }

    /**
     * Private constructor prevents creating GraphBuilder objects.
     * <p>
     * This class only contains static methods, so there is
     * no need to instantiate it.
     */
    private GraphBuilder() {
    }

    /**
     * Generates a random geometric graph using the experiment
     * configuration and a specified attempt number.
     * <p>
     * The attempt number allows different topologies to be
     * generated while keeping the results reproducible.
     *
     * @param cfg     experiment configuration containing the
     *                number of nodes, square dimensions, and
     *                connection radius
     * @param attempt attempt number used to vary the random seed
     *
     * @return generated graph containing node positions
     *         and neighbor relationships
     */
    public static Graph build(ExperimentConfig cfg, int attempt) {

        // Retrieve the desired number of nodes.
        int n = cfg.n();

        // Create a random number generator.
        //
        // The complemented seed (~) helps keep this random
        // sequence separate from the per-node random streams.
        //
        // Adding attempt allows different graph-generation
        // attempts to produce different topologies.
        SplittableRandom rng = new SplittableRandom(~cfg.seed() + attempt);

        // Create arrays to store the coordinates of every node.
        double[] x = new double[n], y = new double[n];

        // Randomly position each node inside the L x L square.
        //
        // Both coordinates are uniformly distributed between
        // 0 (inclusive) and L (exclusive).
        for (int i = 0; i < n; i++) {

            // Generate the horizontal coordinate.
            x[i] = rng.nextDouble(cfg.L());

            // Generate the vertical coordinate.
            y[i] = rng.nextDouble(cfg.L());
        }

        // Calculate the square of the communication radius.
        //
        // Squared distances are used instead of actual distances
        // to avoid repeatedly calculating square roots.
        double r2 = cfg.R() * cfg.R();

        // Create an adjacency array.
        //
        // nb[i] will contain the IDs of all neighbors
        // connected to node i.
        int[][] nb = new int[n][];

        // Examine every node against every other node
        // to determine which pairs should be connected.
        //
        // This requires O(n^2) distance comparisons.
        for (int i = 0; i < n; i++) {

            // Store the current node ID.
            //
            // This is needed because the loop variable changes
            // throughout the loop and must be effectively final
            // when referenced inside the lambda expression.
            int self = i;

            // Generate the list of neighboring node IDs.
            nb[i] = IntStream.range(0, n)

                    // A node cannot be its own neighbor.
                    .filter(j -> j != self

                            // Only include nodes whose squared distance
                            // from the current node is within R squared.
                            && dist2(x, y, self, j) <= r2)

                    // Convert the matching node IDs into an int array.
                    .toArray();
        }

        // Return the completed graph containing:
        // - Node coordinates
        // - Adjacency lists
        return new Graph(x, y, nb);
    }

    /**
     * Generates a graph using the default attempt number (0).
     * <p>
     * This is a convenience method that avoids requiring
     * the caller to explicitly provide an attempt number.
     *
     * @param cfg experiment configuration
     *
     * @return generated random geometric graph
     */
    public static Graph build(ExperimentConfig cfg) {

        // Generate the first graph attempt.
        return build(cfg, 0);
    }

    /**
     * Calculates the squared Euclidean distance between
     * two nodes in the graph.
     * <p>
     * The Euclidean distance formula is:
     * <p>
     * d = sqrt((x1 - x2)^2 + (y1 - y2)^2)
     * <p>
     * Since the graph only needs to determine whether
     * the distance is within R, calculating the square
     * root is unnecessary.
     * <p>
     * Therefore, this method returns:
     * <p>
     * d^2 = (x1 - x2)^2 + (y1 - y2)^2
     *
     * @param x horizontal coordinates of all nodes
     * @param y vertical coordinates of all nodes
     * @param i ID of the first node
     * @param j ID of the second node
     *
     * @return squared Euclidean distance between nodes i and j
     */
    static double dist2(double[] x, double[] y, int i, int j) {

        // Calculate the horizontal and vertical differences.
        double dx = x[i] - x[j];
        double dy = y[i] - y[j];

        // Return the sum of the squared differences.
        return dx * dx + dy * dy;
    }
}
