package pl.shkumat.airquality.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import pl.shkumat.airquality.model.Measurement;
import pl.shkumat.airquality.model.Pollutant;
import pl.shkumat.airquality.model.Sensor;
import pl.shkumat.airquality.model.SensorSource;
import pl.shkumat.airquality.repository.SensorRepository;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "app.fetch.enabled=false")
@Transactional
class DetectionEvaluationTests {

    @Autowired
    private DetectionEvaluation evaluation;

    @Autowired
    private SensorRepository sensorRepository;

    private final Instant end = Instant.now().truncatedTo(ChronoUnit.HOURS);
    private final Map<Long, Sensor> sensors = new HashMap<>();
    private final Map<Long, List<Measurement>> history = new HashMap<>();

    @Test
    void bigLocalSpikeIsFoundAndSmallIsNot() {
        calmSensors();

        List<DetectionEvaluation.Row> rows = evaluation.evaluate(sensors, history, List.of(end));

        // around 20 µg/m³ everywhere: +100 is 6x the background, +10 only 1.5x
        assertThat(row(rows, "local", 100).truePositives()).isEqualTo(1);
        assertThat(row(rows, "local", 100).falsePositives()).isZero();
        assertThat(row(rows, "local", 10).falseNegatives()).isEqualTo(1);
    }

    @Test
    void cityWideRiseGivesNoFalseAlarms() {
        calmSensors();

        List<DetectionEvaluation.Row> rows = evaluation.evaluate(sensors, history, List.of(end));

        assertThat(row(rows, "city", 0).falsePositives()).isZero();
        assertThat(row(rows, "city", 100).falsePositives()).isZero();
        assertThat(row(rows, "city", 100).negatives()).isEqualTo(4);
    }

    private DetectionEvaluation.Row row(List<DetectionEvaluation.Row> rows, String scenario, double delta) {
        return rows.stream()
                .filter(r -> r.pollutant() == Pollutant.PM25 && r.scenario().equals(scenario) && r.delta() == delta
                        && r.zThreshold() == 2 && r.backgroundFactor() == 2.5)
                .findFirst()
                .orElseThrow();
    }

    // four sensors close to each other, far from Wroclaw, with a few hours of values around 20
    private void calmSensors() {
        calmSensor("a", 54.35, 18.65, 20);
        calmSensor("b", 54.36, 18.65, 20);
        calmSensor("c", 54.37, 18.65, 21);
        calmSensor("d", 54.35, 18.66, 19);
    }

    private void calmSensor(String externalId, double lat, double lon, double pm25) {
        Sensor sensor = sensorRepository.save(new Sensor(SensorSource.SENSOR_COMMUNITY, "eval-" + externalId, lat, lon));
        List<Measurement> measurements = new ArrayList<>();
        for (int hour = 8; hour >= 0; hour--) {
            measurements.add(new Measurement(sensor.getId(), end.minus(Duration.ofHours(hour)), pm25 + (hour % 2), pm25 + 5, 60));
        }
        sensors.put(sensor.getId(), sensor);
        history.put(sensor.getId(), measurements);
    }
}
