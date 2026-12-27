package dev.sightline;

/** Implemented on Flywheel's per-instance handles, including indirect handles. */
public interface FlywheelOwnership {
    boolean sightline$hide();
    boolean sightline$owned();
    void sightline$restore();
}
