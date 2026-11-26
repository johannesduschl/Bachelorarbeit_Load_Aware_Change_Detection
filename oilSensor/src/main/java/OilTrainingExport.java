import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class OilTrainingExport {

    private static final int DATA_SIZE = 1_000_000;
    private static final double TRAIN_RATIO = 0.70;
    private static final double TEST_START_RATIO = 0.85;

    public static void main(String[] args) throws Exception {
        OilDataLoader loader = new OilDataLoader();
        List<OilData> data = loader.loadOilData(DATA_SIZE);
        if (data == null || data.size() < 100) throw new IllegalStateException("Insufficient oil data");

        int trainEnd = (int) (data.size() * TRAIN_RATIO);
        int testStart = (int) (data.size() * TEST_START_RATIO);

        Path directory = Path.of("forecast-data");
        Files.createDirectories(directory);

        try (BufferedWriter writer = Files.newBufferedWriter(directory.resolve("oil_train.csv"))) {
            writer.write("temperature");
            writer.newLine();

            for (int i = 0; i < trainEnd; i++) {
                writer.write(Double.toString(data.get(i).getOilTemperature()));
                writer.newLine();
            }
        }

        try (BufferedWriter writer = Files.newBufferedWriter(directory.resolve("oil_test_truth.csv"))) {
            writer.write("sequence_index,temperature");
            writer.newLine();

            for (int i = testStart; i < data.size(); i++) {
                writer.write(i + "," + data.get(i).getOilTemperature());
                writer.newLine();
            }
        }

        System.out.println("[OilTrainingExport] Training observations: " + trainEnd);
        System.out.println("[OilTrainingExport] Validation observations: " + (testStart - trainEnd));
        System.out.println("[OilTrainingExport] Test observations: " + (data.size() - testStart));
        System.out.println("[OilTrainingExport] Export completed: " + directory.toAbsolutePath());
    }
}