package edu.sjsu.cs262.gossip;

import edu.sjsu.cs262.gossip.config.ExperimentConfig;
import edu.sjsu.cs262.gossip.sim.Experiment;

import java.nio.file.Path;
import java.util.Locale;

/**
 * Main entry point of the gossip simulation application.
 * <p>
 * Responsibilities:
 * 1. Read simulation parameters from command-line arguments.
 * 2. Create an ExperimentConfig containing those parameters.
 * 3. Generate an output CSV filename based on the experiment settings.
 * 4. Execute the experiment.
 * 5. Print the final simulation results and output file location.
 * <p>
 * Example usage:
 * <p>
 * java ... Main n=1000 L=500 R=50 tickMs=50
 *     algorithm=PUSH_SUM field=SMOOTH churn=0.5
 *     loss=0.05 durationSec=120 seed=42
 */
public final class Main {

    /**
     * Private constructor prevents creating Main objects.
     * <p>
     * This class only contains the static main method,
     * so creating an instance is unnecessary.
     */
    private Main() {
    }

    /**
     * Application entry point.
     * <p>
     * Reads command-line arguments, configures the experiment,
     * runs the simulation, and prints the resulting metrics.
     *
     * @param args command-line arguments specifying simulation settings
     * @throws Exception if an error occurs while executing the experiment
     */
    static void main(String[] args) throws Exception {

        // Parse command-line arguments and create the configuration.
        //
        // Example:
        // n=1000 algorithm=PUSH_SUM churn=0.5
        //
        // ExperimentConfig handles parsing, default values,
        // and validation of the supplied parameters.
        var cfg = ExperimentConfig.fromArgs(args);

        // Generate the output CSV file path.
        //
        // Results are stored inside the "results" directory.
        //
        // The filename includes important experiment parameters
        // so that different simulation runs can be distinguished.
        var csv = Path.of("results", String.format(

                // Locale.ROOT ensures consistent formatting
                // regardless of the computer's regional settings.
                Locale.ROOT,

                // Define the CSV filename format.
                //
                // %s  = algorithm name
                // %d  = integer value
                // %.3f = floating-point value with 3 decimal places
                //
                // The filename records:
                // algorithm, node count, area size, communication radius,
                // tick interval, initial field, churn rate,
                // message loss probability, and random seed.
                "%s_n%d_L%s_R%.3f_tick%dms_%s_churn%s_loss%s_seed%d.csv",

                // Algorithm used in the experiment.
                // Converted to lowercase for the filename.
                cfg.algorithm().name().toLowerCase(Locale.ROOT),

                // Number of initial nodes.
                cfg.n(),

                // Side length of the simulation area.
                cfg.L(),

                // Communication radius.
                // Formatted to three decimal places.
                cfg.R(),

                // Mean interval between node ticks, in milliseconds.
                cfg.meanTick().toMillis(),

                // Initial temperature field.
                // Converted to lowercase.
                cfg.field().name().toLowerCase(Locale.ROOT),

                // Network-wide churn event rate per second.
                cfg.churnRate(),

                // Probability that an individual message is lost.
                cfg.lossProbability(),

                // Random seed used for reproducibility.
                cfg.seed())
        );

        // Print the complete experiment configuration.
        //
        // This is useful for verifying that the intended
        // parameters were loaded correctly.
        System.out.println(cfg);

        // Execute the experiment.
        //
        // Experiment.run() handles the actual simulation,
        // including node creation, network initialization,
        // gossip execution, monitoring, and shutdown.
        //
        // The generated CSV path tells the experiment where
        // to save its measurement data.
        Experiment.Result result = Experiment.run(cfg, csv);

        // Print the final recorded monitoring sample.
        //
        // Includes metrics such as:
        // - Elapsed simulation time
        // - Number of alive nodes
        // - Number of connected components
        // - RMS estimation error
        // - Maximum estimation error
        // - Bias and total mass
        System.out.println("final sample: " + result.last());

        // Print network traffic statistics.
        //
        // Includes transmission attempts, delivered messages,
        // dropped messages, and messages sent to dead nodes.
        System.out.println("traffic:      " + result.traffic());

        // Print the mass conservation results.
        //
        // Useful for checking whether the gossip algorithm
        // preserved the total sum and weight throughout the run,
        // accounting for lost and pending messages as appropriate.
        System.out.println("conservation: " + result.conservation());

        // Print the absolute path of the generated CSV file.
        //
        // This makes it easier to locate the experiment results.
        System.out.println("csv:          " + csv.toAbsolutePath());
    }
}
