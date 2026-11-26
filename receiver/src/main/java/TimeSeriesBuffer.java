
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

public class TimeSeriesBuffer {
    private final NavigableMap<Long, Double> observations = new TreeMap<>();
    private final int maxObservations;

    public TimeSeriesBuffer(int maxObservations) {
        if (maxObservations < 1) throw new IllegalArgumentException("maxObservations must be positive");
        this.maxObservations = maxObservations;
    }

    public synchronized void addObservation(SensorObservation observation) {
        observations.put(observation.sequenceIndex(), observation.temperature());
        while (observations.size() > maxObservations) observations.pollFirstEntry();
    }

    public synchronized double[] getWindow(long forecastIndex, int windowSize) {
        if (windowSize < 1) throw new IllegalArgumentException("windowSize must be positive");
        if (forecastIndex < windowSize - 1) return null;

        double[] window = new double[windowSize];
        long startIndex = forecastIndex - windowSize + 1;

        for (int i = 0; i < windowSize; i++) {
            Map.Entry<Long, Double> entry = observations.floorEntry(startIndex + i);
            if (entry == null) return null;
            window[i] = entry.getValue();
        }

        return window;
    }

    public synchronized ForecastSnapshot snapshot(long forecastIndex, int windowSize) {
        return new ForecastSnapshot(getLatestObservedIndex(forecastIndex), getWindow(forecastIndex, windowSize));
    }

    public record ForecastSnapshot(long latestProcessedIndex, double[] window) {}

    public synchronized long getLatestObservedIndex(long forecastIndex) {
        Map.Entry<Long, Double> entry = observations.floorEntry(forecastIndex);
        return entry == null ? -1 : entry.getKey();
    }

    public synchronized int size() {
        return observations.size();
    }
}
