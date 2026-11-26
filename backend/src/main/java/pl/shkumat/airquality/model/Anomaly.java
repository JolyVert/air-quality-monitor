package pl.shkumat.airquality.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "anomaly")
@IdClass(AnomalyId.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Anomaly {

    @Id
    @Column(name = "sensor_id")
    private Long sensorId;

    @Id
    @Column(name = "detected_at")
    private Instant detectedAt;

    @Id
    @Enumerated(EnumType.STRING)
    private Pollutant pollutant;

    // PM2.5 or PM10 of the sensor, µg/m³
    @Column(nullable = false)
    private double concentration;

    @Column(name = "z_score", nullable = false)
    private double zScore;

    // median of the same pollutant at neighbouring outdoor sensors at the same time
    @Column(nullable = false)
    private double background;

    public Anomaly(Long sensorId, Instant detectedAt, Pollutant pollutant,
                   double concentration, double zScore, double background) {
        this.sensorId = sensorId;
        this.detectedAt = detectedAt;
        this.pollutant = pollutant;
        this.concentration = concentration;
        this.zScore = zScore;
        this.background = background;
    }
}
