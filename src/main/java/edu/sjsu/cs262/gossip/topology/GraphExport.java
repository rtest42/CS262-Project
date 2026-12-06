package edu.sjsu.cs262.gossip.topology;

import edu.sjsu.cs262.gossip.topology.GraphBuilder.Graph;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Saves a graph as an undirected edge list (columns i,j with i < j) so other tools can analyze it. */
public final class GraphExport {

    private GraphExport() {}

    public static void write(Graph g, Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        try (BufferedWriter out = Files.newBufferedWriter(file)) {
            out.write("i,j");
            out.newLine();
            for (int i = 0; i < g.size(); i++) {
                for (int j : g.neighbors()[i]) {
                    if (i < j) {                  // each undirected edge once
                        out.write(i + "," + j);
                        out.newLine();
                    }
                }
            }
        }
    }
}
