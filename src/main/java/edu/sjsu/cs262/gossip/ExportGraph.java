package edu.sjsu.cs262.gossip;

import edu.sjsu.cs262.gossip.config.ExperimentConfig;
import edu.sjsu.cs262.gossip.topology.GraphBuilder;
import edu.sjsu.cs262.gossip.topology.GraphChecks;
import edu.sjsu.cs262.gossip.topology.GraphExport;

import java.nio.file.Path;

/**
 * Builds the starting graph for a configuration and saves it, without running any simulation.
 * Usage: java -cp target/classes edu.sjsu.cs262.gossip.ExportGraph n=1000 L=500 R=50 seed=42
 */
public final class ExportGraph {

    private ExportGraph() {
    }

    public static void main(String[] args) throws Exception {
        var cfg = ExperimentConfig.fromArgs(args);
        var graph = GraphBuilder.build(cfg);            // attempt 0, the first graph a run with this seed gets

        System.out.println("nodes: " + graph.size() + "   connected: " + GraphChecks.isConnected(graph));

        var file = Path.of("results", "graphs",
                "n" + cfg.n() + "_R" + cfg.R() + "_seed" + cfg.seed() + ".csv");
        GraphExport.write(graph, file);
        System.out.println("saved " + file.toAbsolutePath());
    }
}
