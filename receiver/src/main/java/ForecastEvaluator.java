
import java.io.BufferedReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;

public class ForecastEvaluator {
    public static void main(String[] args) throws Exception {
        Path truthFile = Path.of(System.getenv().getOrDefault("TRUTH_FILE", "forecast-data/oil_test_truth.csv"));
        Path forecastFile = Path.of("results/receiver_forecasts.csv");
        Map<Long, Double> truth = new HashMap<>();

        try (BufferedReader reader = Files.newBufferedReader(truthFile)) {
            reader.readLine();
            String line;
            while ((line = reader.readLine()) != null) {
                String[] values = line.split(",");
                truth.put(Long.parseLong(values[0]), Double.parseDouble(values[1]));
            }
        }

        int evaluated = 0;
        int skipped = 0;
        double mlAbsoluteError = 0;
        double mlSquaredError = 0;

        try (BufferedReader reader = Files.newBufferedReader(forecastFile)) {
            reader.readLine();
            String line;
            while ((line = reader.readLine()) != null) {
                String[] values = line.split(",");
                long targetIndex = Long.parseLong(values[1]);
                boolean validWindow = Boolean.parseBoolean(values[5]);
                double prediction = Double.parseDouble(values[6]);
                Double actual = truth.get(targetIndex);

                if (!validWindow || actual == null || !Double.isFinite(prediction)) {
                    skipped++;
                    continue;
                }

                double mlError = prediction - actual;
                mlAbsoluteError += Math.abs(mlError);
                mlSquaredError += mlError * mlError;
                evaluated++;
            }
        }

        if (evaluated == 0) throw new IllegalStateException("No valid forecasts to evaluate");

        System.out.println("[ForecastEvaluator] Evaluated forecasts: " + evaluated);
        System.out.println("[ForecastEvaluator] Skipped forecasts: " + skipped);
        System.out.printf(Locale.US, "[ForecastEvaluator] Smile MAE: %.6f | RMSE: %.6f%n", mlAbsoluteError / evaluated, Math.sqrt(mlSquaredError / evaluated));
    }
}
