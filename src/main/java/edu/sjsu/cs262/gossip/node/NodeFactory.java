package edu.sjsu.cs262.gossip.node;

/**
 * Factory interface responsible for creating gossip nodes.
 * <p>
 * Provides a common way to create nodes without requiring
 * the rest of the simulation to know which specific node
 * implementation is being instantiated.
 * <p>
 * Experiment uses this factory to create the initial nodes.
 * ChurnController uses the same factory to create new nodes
 * when nodes join the network.
 * <p>
 * The actual implementation determines which gossip algorithm
 * is used, such as:
 * <p>
 * - PairwiseNode
 * - PushSumNode
 * - MomentumNode
 * - HybridNode
 * <p>
 * Using an interface makes the simulation more flexible because
 * different node implementations can be supplied without
 * modifying Experiment or ChurnController.
 *
 * @see GossipNode
 */
@FunctionalInterface
public interface NodeFactory {

    /**
     * Creates a new gossip node.
     * <p>
     * The implementation decides which concrete GossipNode
     * subclass should be instantiated.
     *
     * @param id unique identifier assigned to the new node
     * @param x horizontal coordinate in the simulation area
     * @param y vertical coordinate in the simulation area
     * @param value initial temperature reading assigned to the node
     *
     * @return newly created gossip node
     */
    GossipNode create(int id, double x, double y, double value);
}
