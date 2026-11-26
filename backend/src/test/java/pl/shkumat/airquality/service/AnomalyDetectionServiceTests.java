package pl.shkumat.airquality.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import pl.shkumat.airquality.model.Anomaly;
import pl.shkumat.airquality.model.Measurement;
import pl.shkumat.airquality.model.Pollutant;
import pl.shkumat.airquality.model.Sensor;
import pl.shkumat.airquality.model.SensorSource;
import pl.shkumat.airquality.repository.AnomalyRepository;
import pl.shkumat.airquality.repository.MeasurementRepository;
import pl.shkumat.airquality.repository.SensorRepository;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@SpringBootTest(properties = {
        "app.fetch.enabled=false",
        "app.detection.z-threshold=3"
})
@Transactional
class AnomalyDetectionServiceTests {

    @Autowired
    private AnomalyDetectionService detectionService;

    @Autowired
    private SensorRepository sensorRepository;

    @Autowired
    private MeasurementRepository measurementRepository;

    @Autowired
    private AnomalyRepository anomalyRepository;

    @Test
    void flagsOnlyTheSensorThatSpiked() {
        Sensor spiked = sensor("a", 54.35, 18.65);
        Sensor neighbour1 = sensor("b", 54.36, 18.65);
        Sensor neighbour2 = sensor("c", 54.37, 18.65);
        Sensor neighbour3 = sensor("d", 54.35, 18.66);
        Instant end = Instant.now().truncatedTo(ChronoUnit.HOURS);
        history(spiked, end, 20);
        history(neighbour1, end, 20);
        history(neighbour2, end, 21);
        history(neighbour3, end, 19);
        // now: only "a" jumps
        save(spiked, end, 80, 90);
        save(neighbour1, end, 22, 30);
        save(neighbour2, end, 21, 28);
        save(neighbour3, end, 20, 27);
        measurementRepository.flush();

        detectionService.run();

        List<Anomaly> ours = anomaliesOf(spiked, neighbour1, neighbour2, neighbour3);
        assertThat(ours).extracting(Anomaly::getSensorId).containsOnly(spiked.getId());
        Anomaly pm25 = ours.stream().filter(a -> a.getPollutant() == Pollutant.PM25).findFirst().orElseThrow();
        assertThat(pm25.getConcentration()).isEqualTo(80.0);
        assertThat(pm25.getZScore()).isGreaterThan(3);
    }

    @Test
    void pm10SpikeAloneIsFlaggedAsPm10() {
        Sensor spiked = sensor("a", 54.35, 18.65);
        Sensor neighbour1 = sensor("b", 54.36, 18.65);
        Sensor neighbour2 = sensor("c", 54.37, 18.65);
        Sensor neighbour3 = sensor("d", 54.35, 18.66);
        Instant end = Instant.now().truncatedTo(ChronoUnit.HOURS);
        history(spiked, end, 20);
        history(neighbour1, end, 20);
        history(neighbour2, end, 21);
        history(neighbour3, end, 19);
        // coarse dust only, PM2.5 stays as before
        save(spiked, end, 21, 120);
        save(neighbour1, end, 20, 26);
        save(neighbour2, end, 21, 27);
        save(neighbour3, end, 19, 25);
        measurementRepository.flush();

        detectionService.run();

        assertThat(anomaliesOf(spiked, neighbour1, neighbour2, neighbour3))
                .extracting(Anomaly::getSensorId, Anomaly::getPollutant)
                .containsExactly(tuple(spiked.getId(), Pollutant.PM10));
    }

    @Test
    void cityWideRiseIsNotSaved() {
        Sensor a = sensor("a", 54.35, 18.65);
        Sensor b = sensor("b", 54.36, 18.65);
        Sensor c = sensor("c", 54.37, 18.65);
        Sensor d = sensor("d", 54.35, 18.66);
        Instant end = Instant.now().truncatedTo(ChronoUnit.HOURS);
        history(a, end, 20);
        history(b, end, 20);
        history(c, end, 21);
        history(d, end, 19);
        save(a, end, 120, 150);
        save(b, end, 118, 148);
        save(c, end, 122, 155);
        save(d, end, 119, 149);
        measurementRepository.flush();

        detectionService.run();

        assertThat(anomaliesOf(a, b, c, d)).isEmpty();
    }

    // the dev database also has real Wroclaw sensors, so only the test sensors are checked
    private List<Anomaly> anomaliesOf(Sensor... sensors) {
        List<Long> ids = Arrays.stream(sensors).map(Sensor::getId).toList();
        return anomalyRepository.findAll().stream()
                .filter(anomaly -> ids.contains(anomaly.getSensorId()))
                .toList();
    }

    private Sensor sensor(String externalId, double lat, double lon) {
        return sensorRepository.save(new Sensor(SensorSource.SENSOR_COMMUNITY, externalId, lat, lon));
    }

    private void history(Sensor sensor, Instant end, double pm25) {
        for (int hour = 8; hour >= 1; hour--) {
            save(sensor, end.minus(Duration.ofHours(hour)), pm25 + (hour % 2), pm25 + 5 + (hour % 2));
        }
    }

    private void save(Sensor sensor, Instant at, double pm25, double pm10) {
        measurementRepository.save(new Measurement(sensor.getId(), at.truncatedTo(ChronoUnit.MICROS), pm25, pm10, 60));
    }
}
