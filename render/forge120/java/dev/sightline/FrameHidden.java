package dev.sightline;

/** Only the render thread touches these marks. Colorwheel retains its own instance and shadow data. */
public interface FrameHidden {
    void sightline$mark(long epoch);
    boolean sightline$marked(long epoch);
}
