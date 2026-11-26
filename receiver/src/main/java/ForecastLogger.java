import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

public class ForecastLogger implements AutoCloseable {
    private final BufferedWriter writer;

    public ForecastLogger(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        writer = Files.newBufferedWriter(file);
        writer.write("forecast_index,target_index,latest_processed_index,data_age,queue_size,valid_window,predicted_temperature,naive_temperature,inference_ns");
        writer.newLine();
        writer.flush();
    }

    public synchronized void write(long forecastIndex, int horizon, long latestProcessedIndex, int queueSize, double prediction, double naivePrediction, long inferenceNs, boolean valid) throws IOException {
        long dataAge = latestProcessedIndex < 0 ? -1 : forecastIndex - latestProcessedIndex;
        writer.write(String.format(Locale.US, "%d,%d,%d,%d,%d,%b,%.10f,%.10f,%d%n", forecastIndex, forecastIndex + horizon, latestProcessedIndex, dataAge, queueSize, valid, prediction, naivePrediction, inferenceNs));
        writer.flush();
    }

    @Override
    public synchronized void close() throws IOException {
        writer.close();
    }
}