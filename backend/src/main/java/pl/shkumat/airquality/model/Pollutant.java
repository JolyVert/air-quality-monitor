package pl.shkumat.airquality.model;

/**
 * What the detection looks at. Both use the same algorithm and the same thresholds.
 */
public enum Pollutant {
    PM25,
    PM10;

    public Double of(Measurement measurement) {
        return this == PM25 ? measurement.getPm25() : measurement.getPm10();
    }
}
