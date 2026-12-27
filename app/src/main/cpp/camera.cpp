#include "camera.h"
#include <algorithm>

void Camera::matrix(double left, double top, double side, double units, float out[16]) const {
    const double s = side / units * size, ox = (left - x) * size, oy = (top - y) * size;
    // Nothing on the map is nearer to the eye than this, and depth is how far beyond it a point is.
    const double nearest = eye * .1;
    // How a step of the given size across the screen, down it and up from the ground changes what is seen.
    auto column = [&](int i, double across, double down, double up, double far) {
        const double w = far - down * sinT - up * cosT;
        out[i] = float(2 * eye / width * across);
        // Vulkan has y going down the screen, as here.
        out[i + 1] = float(2 * eye / height * (down * cosT - up * sinT) + 2 * lower / height * w);
        out[i + 2] = float(w);
        out[i + 3] = float(w);
    };
    column(0, cosB * s, -sinB * s, 0, 0);
    column(4, sinB * s, cosB * s, 0, 0);
    column(8, 0, 0, s, 0);
    column(12, ox * cosB + oy * sinB, -ox * sinB + oy * cosB, 0, eye);
    out[14] -= float(nearest);
}

std::vector<TileId> Camera::tiles(int z, double least) const {
    double up = 0;
    if (least > 0 && sinT > 0) {
        const double far = eye * (1 / least - 1) / sinT;
        up = std::max(0.0, height / 2.0 + lower - far * cosT * least);
    }
    double xs[4], ys[4];
    const double n = std::ldexp(1.0, z);
    const double corners[4][2] = {{0, up}, {double(width), up}, {double(width), double(height)}, {0, double(height)}};
    for (int i = 0; i < 4; i++) {
        unproject(corners[i][0], corners[i][1], xs[i], ys[i]);
        xs[i] *= n;
        ys[i] *= n;
    }
    // Whether a unit square meets the quad: no edge of the quad may have it all outside.
    auto touches = [&](double l, double t) {
        for (int i = 0; i < 4; i++) {
            const int j = (i + 1) & 3;
            const double ex = xs[j] - xs[i], ey = ys[j] - ys[i];
            if (std::max(0.0, -ey) + std::max(0.0, ex) + ex * (t - ys[i]) - ey * (l - xs[i]) < 0)
                return false;
        }
        return true;
    };
    const auto [x0, x1] = std::minmax_element(xs, xs + 4);
    const auto [y0, y1] = std::minmax_element(ys, ys + 4);
    std::vector<TileId> out;
    const int across = 1 << z;
    for (int ty = std::max(0, int(std::floor(*y0))); ty <= std::min(across - 1, int(std::ceil(*y1)) - 1); ty++)
        for (int tx = int(std::floor(*x0)); tx < int(std::ceil(*x1)) && out.size() < 400; tx++)
            if (touches(tx, ty)) {
                const int lap = tx >= 0 ? tx / across : -((across - 1 - tx) / across);
                out.push_back({z, tx - lap * across, ty, lap});
            }
    const double cx = x * n - .5, cy = y * n - .5;
    auto away = [&](const TileId& t) {
        return std::hypot(t.x + double(t.lap) * across - cx, t.y - cy);
    };
    std::sort(out.begin(), out.end(), [&](const TileId& a, const TileId& b) { return away(a) < away(b); });
    return out;
}
