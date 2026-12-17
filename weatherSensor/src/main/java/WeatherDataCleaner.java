
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;

public class WeatherDataCleaner {
    private static final int SENSOR_ID = 31;
    private static final LocalDateTime CUTOFF = LocalDateTime.of(2004, 3, 23, 0, 0);

    public void createCleanedData() throws IOException {
        InputStream input = getClass().getClassLoader().getResourceAsStream("data.txt");
        if (input == null) throw new IOException("Original dataset data.txt not found");

        Path output = Path.of("src", "main", "resources", "data_cleaned.txt");
        Files.createDirectories(output.getParent());

        int count = 0;

        try (BufferedReader br = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
             BufferedWriter bw = Files.newBufferedWriter(output, StandardCharsets.UTF_8)) {

            String line;
            while ((line = br.readLine()) != null) {
                String[] split = line.trim().split("\\s+");
                if (split.length < 6) continue;

                try {
                    int sensorId = Integer.parseInt(split[3]);
                    if (sensorId != SENSOR_ID) continue;

                    LocalDateTime timestamp = LocalDateTime.parse(split[0] + "T" + split[1]);
                    if (!timestamp.isBefore(CUTOFF)) continue;

                    double temperature = Double.parseDouble(split[4]);
                    if (!Double.isFinite(temperature)) continue;

                    bw.write(line);
                    bw.newLine();
                    count++;
                } catch (RuntimeException e) {
                    continue;
                }
            }
        }

        System.out.println("Sensor ID: " + SENSOR_ID);
        System.out.println("Valid observations: " + count);
        System.out.println("Saved to: " + output.toAbsolutePath());
    }

    public static void main(String[] args) throws IOException {
        new WeatherDataCleaner().createCleanedData();
    }
}
