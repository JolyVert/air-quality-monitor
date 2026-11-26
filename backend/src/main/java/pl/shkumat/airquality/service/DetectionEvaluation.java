package pl.shkumat.airquality.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import pl.shkumat.airquality.model.Measurement;
import pl.shkumat.airquality.model.Pollutant;
import pl.shkumat.airquality.model.Sensor;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Evaluation of the detection on synthetic anomalies. Nothing is written to the database.
 * <p>
 * For every moment one random sensor gets +delta µg/m³ on its current value (a local source
 * appears next to it), its history stays as it was. Detecting it is a true positive, any other
 * flagged sensor is a false positive. In the city-wide scenario every sensor gets the same +delta,
 * so every flagged sensor is a false alarm. Delta 0 in that scenario is the data without changes.
 * <p>
 * At every moment only sensors with a new reading since the previous moment are checked, so one
 * reading is never counted twice (also while the application was not running and nothing new came).
 */
@Component
public class DetectionEvaluation {

    public static final double[] Z_THRESHOLDS = {1, 2, 3};
    public static final double[] BACKGROUND_FACTORS = {1.5, 2, 2.5, 3};
    public static final double[] DELTAS = {10, 25, 50, 100};
    private static final long SEED = 42;

    private final AnomalyDetectionService detectionService;
    private final int minSamples;

    public DetectionEvaluation(AnomalyDetectionService detectionService,
                               @Value("${app.detection.min-samples}") int minSamples) {
        this.detectionService = detectionService;
        this.minSamples = minSamples;
    }

    /**
     * @param sensors outdoor sensors by id
     * @param history all measurements of every sensor, oldest first
     * @param moments times at which the detection is run
     */
    public List<Row> evaluate(Map<Long, Sensor> sensors, Map<Long, List<Measurement>> history, List<Instant> moments) {
        List<Row> rows = new ArrayList<>();
        for (Pollutant pollutant : Pollutant.values()) {
            rows.addAll(evaluate(pollutant, sensors, history, moments));
        }
        return rows;
    }

    private List<Row> evaluate(Pollutant pollutant, Map<Long, Sensor> sensors,
                               Map<Long, List<Measurement>> history, List<Instant> moments) {
        List<Moment> prepared = new ArrayList<>();
        // the same seed for both pollutants, so the runs can be repeated
        Random random = new Random(SEED);
        for (int i = 0; i < moments.size(); i++) {
            Instant at = moments.get(i);
            Instant previousAt = i > 0 ? moments.get(i - 1) : at.minus(Duration.ofHours(1));
            Moment moment = prepare(pollutant, sensors, history, at, previousAt);
            if (moment.eligible().size() < 2) {
                continue;
            }
            Long target = moment.eligible().get(random.nextInt(moment.eligible().size()));
            prepared.add(new Moment(moment.current(), moment.previous(), moment.eligible(), target));
        }

        List<Row> rows = new ArrayList<>();
        for (double zThreshold : Z_THRESHOLDS) {
            for (double backgroundFactor : BACKGROUND_FACTORS) {
                AnomalyDetector detector = new AnomalyDetector(minSamples, zThreshold, backgroundFactor);
                Params params = new Params(pollutant, zThreshold, backgroundFactor);
                rows.add(cityWide(detector, sensors, prepared, params, 0));
                for (double delta : DELTAS) {
                    rows.add(local(detector, sensors, prepared, params, delta));
                    rows.add(cityWide(detector, sensors, prepared, params, delta));
                }
            }
        }
        return rows;
    }

    private Row local(AnomalyDetector detector, Map<Long, Sensor> sensors, List<Moment> moments,
                      Params params, double delta) {
        int tp = 0;
        int fn = 0;
        int fp = 0;
        int negatives = 0;
        for (Moment moment : moments) {
            Map<Long, Double> current = new HashMap<>(moment.current());
            current.put(moment.target(), current.get(moment.target()) + delta);
            for (Long id : moment.eligible()) {
                boolean flagged = isLocal(detector, sensors.get(id), moment, current, sensors);
                if (id.equals(moment.target())) {
                    if (flagged) {
                        tp++;
                    } else {
                        fn++;
                    }
                } else {
                    negatives++;
                    if (flagged) {
                        fp++;
                    }
                }
            }
        }
        return new Row("local", params.pollutant(), params.zThreshold(), params.backgroundFactor(), delta,
                moments.size(), tp, fn, fp, negatives);
    }

    private Row cityWide(AnomalyDetector detector, Map<Long, Sensor> sensors, List<Moment> moments,
                         Params params, double delta) {
        int fp = 0;
        int negatives = 0;
        for (Moment moment : moments) {
            Map<Long, Double> current = new HashMap<>();
            for (Map.Entry<Long, Double> entry : moment.current().entrySet()) {
                current.put(entry.getKey(), entry.getValue() + delta);
            }
            for (Long id : moment.eligible()) {
                negatives++;
                if (isLocal(detector, sensors.get(id), moment, current, sensors)) {
                    fp++;
                }
            }
        }
        return new Row("city", params.pollutant(), params.zThreshold(), params.backgroundFactor(), delta,
                moments.size(), 0, 0, fp, negatives);
    }

    private boolean isLocal(AnomalyDetector detector, Sensor sensor, Moment moment,
                            Map<Long, Double> current, Map<Long, Sensor> sensors) {
        Double background = detectionService.background(sensor, current, sensors);
        AnomalyDetector.Result result = detector.detect(current.get(sensor.getId()), moment.previous().get(sensor.getId()), background);
        return result != null && result.local();
    }

    // what the live detection would see at this time: the newest valid reading of every sensor and its window
    private Moment prepare(Pollutant pollutant, Map<Long, Sensor> sensors, Map<Long, List<Measurement>> history,
                           Instant at, Instant previousAt) {
        Map<Long, Double> current = new HashMap<>();
        Map<Long, List<Double>> previous = new HashMap<>();
        List<Long> fresh = new ArrayList<>();
        for (Long id : sensors.keySet()) {
            Measurement latest = null;
            for (Measurement measurement : history.getOrDefault(id, List.of())) {
                if (measurement.getMeasuredAt().isAfter(at)) {
                    break;
                }
                if (measurement.isValid() && pollutant.of(measurement) != null
                        && measurement.getMeasuredAt().isAfter(at.minus(AnomalyDetectionService.MAX_AGE))) {
                    latest = measurement;
                }
            }
            if (latest != null) {
                current.put(id, pollutant.of(latest));
                previous.put(id, detectionService.previousValues(history.get(id), latest.getMeasuredAt(), pollutant));
                if (latest.getMeasuredAt().isAfter(previousAt)) {
                    fresh.add(id);
                }
            }
        }

        // a sensor can be flagged only with enough own history and enough neighbours, the thresholds do not matter here
        AnomalyDetector any = new AnomalyDetector(minSamples, 0, 1);
        List<Long> eligible = new ArrayList<>();
        for (Long id : fresh.stream().sorted().toList()) {
            Double background = detectionService.background(sensors.get(id), current, sensors);
            if (background != null && any.detect(current.get(id), previous.get(id), background) != null) {
                eligible.add(id);
            }
        }
        return new Moment(current, previous, eligible, null);
    }

    private record Moment(Map<Long, Double> current, Map<Long, List<Double>> previous,
                          List<Long> eligible, Long target) {
    }

    private record Params(Pollutant pollutant, double zThreshold, double backgroundFactor) {
    }

    /**
     * One combination of parameters and one scenario. In the city scenario only false positives are counted.
     */
    public record Row(String scenario, Pollutant pollutant, double zThreshold, double backgroundFactor, double delta,
                      int moments, int truePositives, int falseNegatives, int falsePositives, int negatives) {

        // nothing is injected in the city scenario, so precision has no meaning there
        public Double precision() {
            int flagged = truePositives + falsePositives;
            if (scenario.equals("city") || flagged == 0) {
                return null;
            }
            return (double) truePositives / flagged;
        }

        public Double recall() {
            int injected = truePositives + falseNegatives;
            return injected == 0 ? null : (double) truePositives / injected;
        }

        public double falseAlarmRate() {
            return negatives == 0 ? 0 : (double) falsePositives / negatives;
        }
    }
}
