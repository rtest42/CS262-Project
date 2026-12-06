package edu.sjsu.cs262.gossip.topology;

import edu.sjsu.cs262.gossip.topology.GraphBuilder.Graph;

import java.util.Arrays;
import java.util.IntSummaryStatistics;

/**
 * Performs sanity checks on a generated network graph before
 * an experiment begins.
 * <p>
 * A graph may contain all the expected nodes but still have
 * disconnected sections where some nodes cannot communicate
 * with the rest of the network.
 * <p>
 * This class checks the graph's connectivity and calculates
 * basic statistics about the number of connections each node has.
 * <p>
 * These checks help identify unsuitable network configurations,
 * such as a communication radius {@code R} that is too small.
 */
public final class GraphChecks {

    /**
     * Stores statistics describing the node degrees in a graph.
     * <p>
     * Degree is the number of neighbors directly connected
     * to a particular node.
     *
     * @param min  minimum number of neighbors belonging to any node
     * @param mean average number of neighbors across all nodes
     * @param max  maximum number of neighbors belonging to any node
     */
    public record DegreeStats(int min, double mean, int max) {
    }

    /**
     * Private constructor prevents creating GraphChecks objects.
     * <p>
     * All methods in this class are static, so an instance
     * of the class is unnecessary.
     */
    private GraphChecks() {
    }

    /**
     * Finds all connected components in the graph using
     * Breadth-First Search (BFS).
     * <p>
     * A connected component is a group of nodes where every
     * node can reach every other node through one or more links.
     * <p>
     * For example:
     * <p>
     * Component 1: nodes 0, 1, 2
     * Component 2: nodes 3, 4
     * <p>
     * The returned array would be [3, 2], representing
     * the number of nodes in each component.
     * <p>
     * A fully connected graph produces an array with
     * exactly one element.
     *
     * @param g graph being analyzed
     *
     * @return array containing the size of every connected component
     */
    public static int[] componentSizes(Graph g) {

        // Retrieve the total number of nodes.
        int n = g.size();

        // Tracks whether each node has already been visited.
        //
        // Prevents BFS from processing the same node multiple times.
        boolean[] seen = new boolean[n];

        // Queue used by Breadth-First Search.
        //
        // Stores node IDs waiting to be explored.
        int[] queue = new int[n];

        // Stores the sizes of discovered connected components.
        //
        // At most n components are possible, in the case
        // where every node is isolated.
        int[] sizes = new int[n];

        // Tracks the number of connected components found.
        int count = 0;

        // Examine every node to make sure no component
        // is overlooked.
        for (int start = 0; start < n; start++) {

            // If this node was already visited, it belongs
            // to a component that has already been explored.
            if (seen[start]) continue;

            // Initialize the BFS queue.
            //
            // head = index of the next node to process
            // tail = position where the next node is inserted
            int head = 0, tail = 0;

            // Add the starting node to the queue.
            queue[tail++] = start;

            // Mark the starting node as visited.
            seen[start] = true;

            // Continue until every reachable node has been explored.
            while (head < tail) {

                // Remove the next node from the queue
                // and examine all of its neighbors.
                for (int v : g.neighbors()[queue[head++]]) {

                    // Only process nodes that have not
                    // already been visited.
                    if (!seen[v]) {

                        // Mark the neighbor as visited.
                        seen[v] = true;

                        // Add it to the BFS queue.
                        queue[tail++] = v;
                    }
                }
            }

            // Once BFS finishes, tail represents the number
            // of nodes discovered in this connected component.
            sizes[count++] = tail;
        }

        // Return only the portion of the array containing
        // actual connected component sizes.
        //
        // The original array may have unused positions
        // if fewer than n components were found.
        return Arrays.copyOf(sizes, count);
    }

    /**
     * Determines whether the graph is fully connected.
     * <p>
     * A graph is connected if every node can reach every
     * other node through the graph's edges.
     * <p>
     * A connected graph has exactly one connected component.
     *
     * @param g graph being checked
     *
     * @return true if the graph has exactly one component,
     *         false otherwise
     */
    public static boolean isConnected(Graph g) {

        // Find all connected components.
        //
        // If exactly one component exists, every node
        // belongs to the same connected network.
        return componentSizes(g).length == 1;
    }

    /**
     * Calculates the minimum, average, and maximum node degree.
     * <p>
     * The degree of a node is the number of neighbors
     * directly connected to it.
     * <p>
     * For example, if the adjacency lists are:
     * <p>
     * Node 0: [1, 2]
     * Node 1: [0]
     * Node 2: [0, 1]
     * <p>
     * The node degrees are 2, 1, and 2.
     * <p>
     * Therefore:
     * Minimum degree = 1
     * Average degree = 1.67
     * Maximum degree = 2
     *
     * @param g graph being analyzed
     *
     * @return degree statistics for the graph
     */
    public static DegreeStats degreeStats(Graph g) {

        // Calculate summary statistics for the length
        // of every node's neighbor array.
        //
        // Each array length represents one node's degree.
        IntSummaryStatistics s = Arrays.stream(g.neighbors())
                .mapToInt(a -> a.length)
                .summaryStatistics();

        // Extract the minimum, average, and maximum degrees.
        return new DegreeStats(
                s.getMin(),
                s.getAverage(),
                s.getMax()
        );
    }

    /**
     * Verifies that the graph contains exactly one
     * connected component.
     * <p>
     * If the graph is disconnected, an exception is thrown
     * with information about the number of components
     * and the size of the largest component.
     * <p>
     * This prevents an experiment from silently running
     * on a disconnected network when connectivity is required.
     *
     * @param g graph being validated
     *
     * @throws IllegalStateException if the graph is disconnected
     */
    public static void requireConnected(Graph g) {

        // Find the sizes of all connected components.
        int[] sizes = componentSizes(g);

        // More than one component means the graph is disconnected.
        if (sizes.length > 1) {

            // Throw an exception with useful diagnostic information.
            //
            // The message includes:
            // - Number of connected components
            // - Number of nodes in the largest component
            // - Total number of nodes
            // - Suggestions for fixing the topology
            throw new IllegalStateException(
                    "Graph is disconnected: "
                            + sizes.length
                            + " components, largest has "
                            + Arrays.stream(sizes).max().getAsInt()
                            + " of "
                            + g.size()
                            + " nodes. Increase R or change the seed."
            );
        }
    }
}
