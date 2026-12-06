
import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class WeatherTrainingExport {
    private static final int DATA_SIZE = 1_000_000;
    private static final double TRAIN_RATIO = 0.70;
    private static final double TEST_START_RATIO = 0.85;

    public static void main(String[] args) throws Exception {
        WeatherDataLoader loader = new WeatherDataLoader();
        List<WeatherData> data = loader.loadWeatherData(DATA_SIZE);
        if (data == null || data.size() < 3) throw new IllegalStateException("Insufficient weather data");

        int trainEnd = (int) (data.size() * TRAIN_RATIO);
        int testStart = (int) (data.size() * TEST_START_RATIO);

        Path directory = Path.of("forecast-data");
        Files.createDirectories(directory);
        Path trainingFile = directory.resolve("weather_train.csv");
        Path truthFile = directory.resolve("weather_test_truth.csv");

        try (BufferedWriter writer = Files.newBufferedWriter(trainingFile)) {
            writer.write("temperature");
            writer.newLine();
            for (int i = 0; i < trainEnd; i++) {
                writer.write(Double.toString(data.get(i).getTemperature()));
                writer.newLine();
            }
        }

        try (BufferedWriter writer = Files.newBufferedWriter(truthFile)) {
            writer.write("sequence_index,temperature");
            writer.newLine();
            for (int i = testStart; i < data.size(); i++) {
                writer.write(i + "," + Double.toString(data.get(i).getTemperature()));
                writer.newLine();
            }
        }

        System.out.println("[WeatherTrainingExport] Total observations: " + data.size());
        System.out.println("[WeatherTrainingExport] Training observations: " + trainEnd);
        System.out.println("[WeatherTrainingExport] Validation observations: " + (testStart - trainEnd));
        System.out.println("[WeatherTrainingExport] Test observations: " + (data.size() - testStart));
        System.out.println("[WeatherTrainingExport] Training file: " + trainingFile);
        System.out.println("[WeatherTrainingExport] Ground truth file: " + truthFile);
    }
}
