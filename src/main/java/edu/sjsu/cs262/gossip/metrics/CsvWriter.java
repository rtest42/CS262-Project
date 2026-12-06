package edu.sjsu.cs262.gossip.metrics;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Generic CSV writer that writes Java record objects into a CSV file.
 * <p>
 * This class can write any Java record type without requiring
 * manually specified column names or values.
 * <p>
 * It uses Java Reflection to inspect the components of a record
 * and automatically generates the CSV header from their names.
 * <p>
 * For every record written:
 * - Each record component is accessed using its accessor method.
 * - The component values are converted into strings.
 * - The values are combined into a comma-separated row.
 * - The row is written to the CSV file.
 * <p>
 * The writer flushes the output after every row to help preserve
 * experiment data if the application terminates unexpectedly.
 *
 * @param <T> type of record being written to the CSV file
 */
public final class CsvWriter<T extends Record> implements AutoCloseable {

    // BufferedWriter handles writing text to the CSV file efficiently.
    // It temporarily stores output in memory before sending it to the file.
    private final BufferedWriter out;

    // Stores metadata about the components (columns) of the record.
    // Reflection is used to discover the component names and accessor methods.
    private final RecordComponent[] cols;

    /**
     * Creates a CSV writer for the specified file and record type.
     * <p>
     * The constructor:
     * 1. Retrieves the record components using reflection.
     * 2. Creates the parent directories if they do not exist.
     * 3. Opens the CSV file for writing.
     * 4. Automatically writes the CSV header using record component names.
     * <p>
     * Example:
     * <p>
     * If the record is:
     * <p>
     * record Sample(double time, double mean, double error) {}
     * <p>
     * The generated CSV header will be:
     * <p>
     * time,mean,error
     *
     * @param file path where the CSV file will be created
     * @param type class representing the record type to write
     * @throws IOException if the file or its directories cannot be created
     */
    public CsvWriter(Path file, Class<T> type) throws IOException {

        // Retrieve all components of the specified record.
        // Each component represents one CSV column.
        //
        // For example, a record with fields:
        // time, mean, error
        // will produce three RecordComponent objects.
        this.cols = type.getRecordComponents();

        // Create the parent directory if it does not already exist.
        // toAbsolutePath() converts the file path into an absolute path.
        // getParent() retrieves the directory containing the file.
        Files.createDirectories(
                file.toAbsolutePath().getParent());

        // Open the file and create a BufferedWriter for writing.
        // If the file already exists, its previous contents are overwritten.
        this.out = Files.newBufferedWriter(file);

        // Generate the CSV header automatically using record component names.
        //
        // Arrays.stream() processes the record components.
        // RecordComponent::getName retrieves each component's name.
        // Collectors.joining(",") combines the names with commas.
        //
        // Example output:
        // time,mean,error
        this.out.write(
                Arrays.stream(this.cols)
                        .map(RecordComponent::getName)
                        .collect(Collectors.joining(","))
        );

        // Move to the next line so that subsequent records
        // are written underneath the header.
        this.out.newLine();
    }

    /**
     * Writes one record as a CSV row.
     * <p>
     * The method uses reflection to retrieve the value of every
     * record component from the supplied record object.
     * <p>
     * Each value is converted into a String and combined into
     * a comma-separated row.
     * <p>
     * The writer is flushed after every row to help ensure that
     * experiment results are written to disk regularly.
     * <p>
     * The synchronized keyword prevents multiple threads from
     * writing to the CSV file simultaneously through this method.
     *
     * @param row record object containing the values to write
     * @throws IOException if writing or flushing the file fails
     * @throws IllegalStateException if reflection fails while
     *                               accessing a record component
     */
    public synchronized void write(T row) throws IOException {

        // Create an array to store the string representation
        // of each record component.
        //
        // The number of CSV cells matches the number of record components.
        String[] cells = new String[this.cols.length];

        try {

            // Extract the value of each record component.
            for (int i = 0; i < this.cols.length; i++)

                // getAccessor() retrieves the accessor method
                // associated with the current record component.
                //
                // invoke(row) executes that accessor on the supplied record.
                cells[i] = String.valueOf(
                        this.cols[i].getAccessor().invoke(row));

        } catch (ReflectiveOperationException e) {

            // Reflection failures are converted into an unchecked exception.
            // This indicates that a record component could not be accessed.
            throw new IllegalStateException(e);
        }

        // Combine all extracted values into one comma-separated CSV row.
        //
        // Example:
        // ["1.0", "25.5", "0.02"]
        //
        // Becomes:
        // 1.0,25.5,0.02
        this.out.write(String.join(",", cells));

        // Finish the current CSV row and move to the next line.
        this.out.newLine();

        // Flush buffered data so that the written row is sent to the file.
        // This reduces the amount of data that could remain only in memory
        // if the experiment terminates unexpectedly.
        this.out.flush();
    }

    /**
     * Closes the CSV writer and releases the associated file resources.
     * <p>
     * Closing the writer also flushes any remaining buffered data.
     * <p>
     * This method is synchronized to prevent it from executing
     * simultaneously with another write() operation on the same instance.
     *
     * @throws IOException if an error occurs while closing the file
     */
    @Override
    public synchronized void close() throws IOException {

        // Close the BufferedWriter.
        // Further write operations on this writer will fail.
        this.out.close();
    }
}
