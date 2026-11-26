package flightdiscovery.paull.application.recommendation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Utilidades geometricas para validar rutas candidatas: rumbos, angulo de giro, cruces de
 * tramos y perimetro de la envolvente convexa.
 *
 * <p>Las distancias que se comparan entre si se calculan en una proyeccion plana local
 * (equirectangular centrada en la latitud media), suficiente para la escala de una isla o
 * de un salto entre islas.</p>
 */
final class RouteGeometry {

    private static final double KM_PER_DEGREE = 111.32;

    private RouteGeometry() {
    }

    /** Punto proyectado en km. */
    record Point(double x, double y) {
    }

    static Point project(double latitude, double longitude, double referenceLatitude) {
        double x = longitude * KM_PER_DEGREE * Math.cos(Math.toRadians(referenceLatitude));
        double y = latitude * KM_PER_DEGREE;
        return new Point(x, y);
    }

    /** Rumbo verdadero inicial de a hacia b en grados (0 = norte). */
    static double bearingDegrees(double fromLatitude, double fromLongitude, double toLatitude, double toLongitude) {
        double fromLat = Math.toRadians(fromLatitude);
        double toLat = Math.toRadians(toLatitude);
        double deltaLon = Math.toRadians(toLongitude - fromLongitude);
        double y = Math.sin(deltaLon) * Math.cos(toLat);
        double x = Math.cos(fromLat) * Math.sin(toLat) - Math.sin(fromLat) * Math.cos(toLat) * Math.cos(deltaLon);
        return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0;
    }

    /** Cambio de rumbo entre dos tramos consecutivos, de 0 (recto) a 180 (media vuelta). */
    static double turnAngleDegrees(double incomingBearing, double outgoingBearing) {
        double difference = Math.abs(outgoingBearing - incomingBearing) % 360.0;
        return difference > 180.0 ? 360.0 - difference : difference;
    }

    /** Los segmentos ab y cd se cruzan en su interior (no cuenta compartir un extremo). */
    static boolean segmentsCross(Point a, Point b, Point c, Point d) {
        double d1 = orientation(c, d, a);
        double d2 = orientation(c, d, b);
        double d3 = orientation(a, b, c);
        double d4 = orientation(a, b, d);
        return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0))
                && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0));
    }

    private static double orientation(Point p, Point q, Point r) {
        return (q.x() - p.x()) * (r.y() - p.y()) - (q.y() - p.y()) * (r.x() - p.x());
    }

    /** Distancia en km del punto p al segmento ab (en la proyeccion plana). */
    static double distanceToSegmentKm(Point p, Point a, Point b) {
        double dx = b.x() - a.x();
        double dy = b.y() - a.y();
        double lengthSquared = dx * dx + dy * dy;
        double t = lengthSquared == 0.0 ? 0.0 : ((p.x() - a.x()) * dx + (p.y() - a.y()) * dy) / lengthSquared;
        t = Math.max(0.0, Math.min(1.0, t));
        return Math.hypot(p.x() - (a.x() + t * dx), p.y() - (a.y() + t * dy));
    }

    /** Perimetro de la envolvente convexa (monotone chain). */
    static double convexHullPerimeterKm(List<Point> points) {
        List<Point> sorted = new ArrayList<>(points);
        sorted.sort(Comparator.comparingDouble(Point::x).thenComparingDouble(Point::y));
        if (sorted.size() < 2) {
            return 0.0;
        }
        List<Point> hull = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++) {
            int start = hull.size();
            for (Point point : sorted) {
                while (hull.size() >= start + 2
                        && orientation(hull.get(hull.size() - 2), hull.get(hull.size() - 1), point) <= 0) {
                    hull.remove(hull.size() - 1);
                }
                hull.add(point);
            }
            hull.remove(hull.size() - 1);
            java.util.Collections.reverse(sorted);
        }
        double perimeter = 0.0;
        for (int i = 0; i < hull.size(); i++) {
            Point a = hull.get(i);
            Point b = hull.get((i + 1) % hull.size());
            perimeter += Math.hypot(a.x() - b.x(), a.y() - b.y());
        }
        return perimeter;
    }
}
