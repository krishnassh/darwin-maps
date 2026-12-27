#pragma once
#include <cmath>
#include <cstdint>
#include <vector>

/** Where a tile is: its zoom, column and row, and how many times round the world. */
struct TileId {
    int z, x, y, lap;

    TileId parent(int up) const { return {z - up, x >> up, y >> up, lap}; }

    double size() const { return std::ldexp(1.0, -z); }

    double left() const { return lap + x * size(); }

    double top() const { return y * size(); }
};

struct Point {
    float x, y, scale;
};

/**
 * Where the map is seen from; the same view as Camera.kt, which moves it. The world is a square
 * from 0 to 1, and a tile is 512 dp wide at its own zoom.
 */
struct Camera {
    double x = .5, y = .5, zoom = 2, bearing = 0, tilt = 0, lower = 0;
    int width = 1, height = 1;
    float density = 1;

    double world() const { return 512.0 * density * std::exp2(zoom); }

    /** Works out what the other methods need. Call it once the fields are set. */
    void ready() {
        const double rad = M_PI / 180;
        size = world();
        eye = 1.5 * height;
        cosB = std::cos(bearing * rad);
        sinB = std::sin(bearing * rad);
        cosT = std::cos(tilt * rad);
        sinT = std::sin(tilt * rad);
    }

    Point project(double wx, double wy) const {
        const double dx = (wx - x) * size, dy = (wy - y) * size;
        const double sx = dx * cosB + dy * sinB, sy = -dx * sinB + dy * cosB;
        const double scale = eye / std::fmax(eye - sy * sinT, 1.0);
        return {float(width / 2.0 + sx * scale), float(height / 2.0 + lower + sy * cosT * scale), float(scale)};
    }

    void unproject(double px, double py, double& wx, double& wy) const {
        const double sx = px - width / 2.0, sy = py - height / 2.0 - lower;
        const double down = sy * eye / std::fmax(eye * cosT + sy * sinT, eye * 0.02);
        const double across = sx * (eye - down * sinT) / eye;
        wx = x + (across * cosB - down * sinB) / size;
        wy = y + (across * sinB + down * cosB) / size;
    }

    /** The matrix, by columns, from a square of the world with sides of [units] to the screen. */
    void matrix(double left, double top, double side, double units, float out[16]) const;

    /** The tiles of zoom [z] on the screen, nearest first, leaving out what is seen below [least] of full size. */
    std::vector<TileId> tiles(int z, double least = 0) const;

    bool same(const Camera& o) const {
        return x == o.x && y == o.y && zoom == o.zoom && bearing == o.bearing && tilt == o.tilt && lower == o.lower &&
               width == o.width && height == o.height;
    }

private:
    double size = 1, eye = 1, cosB = 1, sinB = 0, cosT = 1, sinT = 0;
};
