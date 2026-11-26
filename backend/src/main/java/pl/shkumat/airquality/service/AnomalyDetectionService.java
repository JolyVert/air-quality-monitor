package pl.shkumat.airquality.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import pl.shkumat.airquality.model.Anomaly;
import pl.shkumat.airquality.model.AnomalyId;
import pl.shkumat.airquality.model.Measurement;
import pl.shkumat.airquality.model.Pollutant;
import pl.shkumat.airquality.model.Sensor;
import pl.shkumat.airquality.repository.AnomalyRepository;
import pl.shkumat.airquality.repository.MeasurementRepository;
import pl.shkumat.airquality.repository.SensorRepository;
import pl.shkumat.airquality.source.Geo;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs detection for every outdoor sensor that has a recent valid reading,
 * separately for PM2.5 and PM10.
 */
@Slf4j
@Service
public class AnomalyDetectionService {

    // a sensor without a valid reading for this long is left out
    static final Duration MAX_AGE = Duration.ofHours(24);

    private final SensorRepository sensorRepository;
    private final MeasurementRepository measurementRepository;
    private final AnomalyRepository anomalyRepository;
    private final AnomalyDetector detector;
    private final Duration window;
    private final double neighborRadiusKm;
    private final double cityRadiusKm;
    private final int minNeighbors;

    public AnomalyDetectionService(SensorRepository sensorRepository,
                                   MeasurementRepository measurementRepository,
                                   AnomalyRepository anomalyRepository,
                                   AnomalyDetector detector,
                                   @Value("${app.detection.window-hours}") int windowHours,
                                   @Value("${app.detection.neighbor-radius-km}") double neighborRadiusKm,
                                   @Value("${app.area.radius-km}") double cityRadiusKm,
                                   @Value("${app.detection.min-neighbors}") int minNeighbors) {
        this.sensorRepository = sensorRepository;
        this.measurementRepository = measurementRepository;
        this.anomalyRepository = anomalyRepository;
        this.detector = detector;
        this.window = Duration.ofHours(windowHours);
        this.neighborRadiusKm = neighborRadiusKm;
        this.cityRadiusKm = cityRadiusKm;
        this.minNeighbors = minNeighbors;
    }

    /**
     * @return how many local anomalies (PM2.5 and PM10 together) were found in this run
     */
    public int run() {
        Instant now = Instant.now();
        Map<Long, Sensor> sensors = new HashMap<>();
        for (Sensor sensor : sensorRepository.findAll()) {
            if (!sensor.isIndoor()) {
                sensors.put(sensor.getId(), sensor);
            }
        }
        List<Measurement> latest = measurementRepository.findLatestPerSensorSince(now.minus(MAX_AGE));
        Map<Long, List<Measurement>> history = new HashMap<>();
        for (Measurement measurement : measurementRepository.findByMeasuredAtGreaterThanEqual(now.minus(window).minus(MAX_AGE))) {
            history.computeIfAbsent(measurement.getSensorId(), id -> new ArrayList<>()).add(measurement);
        }

        int found = 0;
        for (Pollutant pollutant : Pollutant.values()) {
            found += run(pollutant, sensors, latest, history);
        }
        return found;
    }

    private int run(Pollutant pollutant, Map<Long, Sensor> sensors, List<Measurement> latest,
                    Map<Long, List<Measurement>> history) {
        Map<Long, Measurement> current = new HashMap<>();
        Map<Long, Double> currentValues = new HashMap<>();
        for (Measurement measurement : latest) {
            if (sensors.containsKey(measurement.getSensorId())
                    && measurement.isValid() && pollutant.of(measurement) != null) {
                current.put(measurement.getSensorId(), measurement);
                currentValues.put(measurement.getSensorId(), pollutant.of(measurement));
            }
        }

        int found = 0;
        for (Measurement measurement : current.values()) {
            Long sensorId = measurement.getSensorId();
            List<Double> previous = previousValues(history.getOrDefault(sensorId, List.of()),
                    measurement.getMeasuredAt(), pollutant);
            Double background = background(sensors.get(sensorId), currentValues, sensors);
            AnomalyDetector.Result result = detector.detect(pollutant.of(measurement), previous, background);

            if (result != null && result.local()) {
                anomalyRepository.save(new Anomaly(sensorId, measurement.getMeasuredAt(), pollutant,
                        pollutant.of(measurement), result.zScore(), background));
                found++;
            } else {
                // a later run with more history may decide it is not an anomaly after all
                anomalyRepository.deleteById(new AnomalyId(sensorId, measurement.getMeasuredAt(), pollutant));
            }
        }
        return found;
    }

    // valid values of the pollutant in the window before the given time (also used by the evaluation)
    List<Double> previousValues(List<Measurement> measurements, Instant currentAt, Pollutant pollutant) {
        Instant from = currentAt.minus(window);
        List<Double> values = new ArrayList<>();
        for (Measurement measurement : measurements) {
            Instant at = measurement.getMeasuredAt();
            if (!at.isBefore(currentAt) || at.isBefore(from)) {
                continue;
            }
            if (measurement.isValid() && pollutant.of(measurement) != null) {
                values.add(pollutant.of(measurement));
            }
        }
        return values;
    }

    // median of the current values of the neighbours, or null if there are too few (also used by the evaluation)
    Double background(Sensor sensor, Map<Long, Double> currentValues, Map<Long, Sensor> sensors) {
        List<Double> nearby = neighbourValues(sensor, currentValues, sensors, neighborRadiusKm);
        if (nearby.size() >= minNeighbors) {
            return AnomalyDetector.median(nearby);
        }
        // not enough neighbours nearby, try a wider circle around this sensor
        List<Double> city = neighbourValues(sensor, currentValues, sensors, cityRadiusKm);
        if (city.size() < minNeighbors) {
            return null;
        }
        return AnomalyDetector.median(city);
    }

    private List<Double> neighbourValues(Sensor sensor, Map<Long, Double> currentValues,
                                         Map<Long, Sensor> sensors, double radiusKm) {
        List<Double> values = new ArrayList<>();
        for (Map.Entry<Long, Double> entry : currentValues.entrySet()) {
            if (entry.getKey().equals(sensor.getId())) {
                continue;
            }
            Sensor other = sensors.get(entry.getKey());
            if (other == null) {
                continue;
            }
            if (Geo.distanceKm(sensor.getLatitude(), sensor.getLongitude(),
                    other.getLatitude(), other.getLongitude()) <= radiusKm) {
                values.add(entry.getValue());
            }
        }
        return values;
    }
}
