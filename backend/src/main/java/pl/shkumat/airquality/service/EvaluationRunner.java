package pl.shkumat.airquality.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import pl.shkumat.airquality.model.Measurement;
import pl.shkumat.airquality.model.Sensor;
import pl.shkumat.airquality.repository.MeasurementRepository;
import pl.shkumat.airquality.repository.SensorRepository;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runs the evaluation on synthetic anomalies once and writes the results to a CSV file.
 * Start: mvnw spring-boot:run -Dspring-boot.run.profiles=evaluation
 */
@Slf4j
@Component
@Profile("evaluation")
@RequiredArgsConstructor
public class EvaluationRunner implements CommandLineRunner {

    private final SensorRepository sensorRepository;
    private final MeasurementRepository measurementRepository;
    private final DetectionEvaluation evaluation;

    @Value("${app.detection.window-hours}")
    private int windowHours;

    @Value("${app.detection.z-threshold}")
    private double zThreshold;

    @Value("${app.detection.background-factor}")
    private double backgroundFactor;

    @Value("${app.evaluation.output}")
    private Path output;

    @Override
    public void run(String... args) throws IOException {
        Map<Long, Sensor> sensors = new HashMap<>();
        for (Sensor sensor : sensorRepository.findAll()) {
            if (!sensor.isIndoor()) {
                sensors.put(sensor.getId(), sensor);
            }
        }

        List<Measurement> measurements = measurementRepository.findAllByOrderByMeasuredAt();
        if (measurements.isEmpty()) {
            log.warn("EVALUATION: no measurements in the database");
            return;
        }
        Map<Long, List<Measurement>> history = new HashMap<>();
        for (Measurement measurement : measurements) {
            history.computeIfAbsent(measurement.getSensorId(), id -> new ArrayList<>()).add(measurement);
        }

        // one moment per hour, starting when the first sensors already have a full window
        Instant first = measurements.get(0).getMeasuredAt();
        Instant last = measurements.get(measurements.size() - 1).getMeasuredAt();
        List<Instant> moments = new ArrayList<>();
        for (Instant at = first.plus(Duration.ofHours(windowHours)).truncatedTo(ChronoUnit.HOURS);
             !at.isAfter(last); at = at.plus(Duration.ofHours(1))) {
            moments.add(at);
        }
        log.info("EVALUATION: {} measurements, {} outdoor sensors, {} moments from {} to {}",
                measurements.size(), sensors.size(), moments.size(), moments.get(0), moments.get(moments.size() - 1));

        List<DetectionEvaluation.Row> rows = evaluation.evaluate(sensors, history, moments);
        write(rows);

        log.info("EVALUATION: results for z >= {} and {}x background", zThreshold, backgroundFactor);
        for (DetectionEvaluation.Row row : rows) {
            if (row.zThreshold() == zThreshold && row.backgroundFactor() == backgroundFactor) {
                log.info("  {} {} +{}: precision {}, recall {}, false alarms {} / {}",
                        row.pollutant(), row.scenario(), format(row.delta()), format(row.precision()),
                        format(row.recall()), row.falsePositives(), row.negatives());
            }
        }
        log.info("EVALUATION: written to {}", output.toAbsolutePath());
    }

    private void write(List<DetectionEvaluation.Row> rows) throws IOException {
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(output, StandardCharsets.UTF_8))) {
            out.println("pollutant,scenario,z_threshold,background_factor,delta,moments,tp,fn,fp,negatives,precision,recall,false_alarm_rate");
            for (DetectionEvaluation.Row row : rows) {
                out.println(String.join(",",
                        row.pollutant().name(), row.scenario(),
                        format(row.zThreshold()), format(row.backgroundFactor()), format(row.delta()),
                        String.valueOf(row.moments()), String.valueOf(row.truePositives()),
                        String.valueOf(row.falseNegatives()), String.valueOf(row.falsePositives()),
                        String.valueOf(row.negatives()), format(row.precision()), format(row.recall()),
                        String.format(Locale.ROOT, "%.4f", row.falseAlarmRate())));
            }
        }
    }

    private static String format(Double value) {
        return value == null ? "" : String.format(Locale.ROOT, "%.3f", value);
    }
}
