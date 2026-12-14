"""Forward map projections for the surveyed CRSs (Snyder / EPSG Guidance Note 7-2), stdlib only.
Inputs are degrees on the CRS's own datum; WGS84 is taken as equal to it (about 1 m or less)."""
from math import atan, atan2, asin, cos, log, pi, radians, sin, sqrt, tan

A = 6378137.0
F = 1 / 298.257222101  # GRS80
E2 = F * (2 - F)
E = sqrt(E2)


def _tm(lat, lon, lon0, k0, fe, fn):
    p, l = radians(lat), radians(lon - lon0)
    ep2 = E2 / (1 - E2)
    n = A / sqrt(1 - E2 * sin(p) ** 2)
    t, c, a = tan(p) ** 2, ep2 * cos(p) ** 2, l * cos(p)
    m = A * ((1 - E2 / 4 - 3 * E2**2 / 64 - 5 * E2**3 / 256) * p
             - (3 * E2 / 8 + 3 * E2**2 / 32 + 45 * E2**3 / 1024) * sin(2 * p)
             + (15 * E2**2 / 256 + 45 * E2**3 / 1024) * sin(4 * p)
             - (35 * E2**3 / 3072) * sin(6 * p))
    x = fe + k0 * n * (a + (1 - t + c) * a**3 / 6 + (5 - 18 * t + t * t + 72 * c - 58 * ep2) * a**5 / 120)
    y = fn + k0 * (m + n * tan(p) * (a * a / 2 + (5 - t + 9 * c + 4 * c * c) * a**4 / 24
                                     + (61 - 58 * t + t * t + 600 * c - 330 * ep2) * a**6 / 720))
    return x, y


def _q(p):
    s = sin(p)
    return (1 - E2) * (s / (1 - E2 * s * s) - log((1 - E * s) / (1 + E * s)) / (2 * E))


def _laea(lat, lon, lat0, lon0, fe, fn):
    p, p0, l = radians(lat), radians(lat0), radians(lon - lon0)
    qp = _q(pi / 2)
    b, b0 = asin(_q(p) / qp), asin(_q(p0) / qp)
    rq = A * sqrt(qp / 2)
    d = A * cos(p0) / sqrt(1 - E2 * sin(p0) ** 2) / (rq * cos(b0))
    big = rq * sqrt(2 / (1 + sin(b0) * sin(b) + cos(b0) * cos(b) * cos(l)))
    return fe + big * d * cos(b) * sin(l), fn + big / d * (cos(b0) * sin(b) - sin(b0) * cos(b) * cos(l))


def _lcc(lat, lon, lat0, lon0, sp1, sp2, fe, fn):
    def m(p):
        return cos(p) / sqrt(1 - E2 * sin(p) ** 2)

    def t(p):
        return tan(pi / 4 - p / 2) / ((1 - E * sin(p)) / (1 + E * sin(p))) ** (E / 2)

    p, p0, p1, p2 = map(radians, (lat, lat0, sp1, sp2))
    n = (log(m(p1)) - log(m(p2))) / (log(t(p1)) - log(t(p2)))
    big = m(p1) / (n * t(p1) ** n)
    r, r0, theta = A * big * t(p) ** n, A * big * t(p0) ** n, n * radians(lon - lon0)
    return fe + r * sin(theta), fn + r0 - r * cos(theta)


PROJECTIONS = {
    2193: lambda la, lo: _tm(la, lo, 173.0, 0.9996, 1600000, 10000000),        # NZTM2000
    3067: lambda la, lo: _tm(la, lo, 27.0, 0.9996, 500000, 0),                 # ETRS-TM35FIN
    3035: lambda la, lo: _laea(la, lo, 52, 10, 4321000, 3210000),              # ETRS89-LAEA
    3057: lambda la, lo: _lcc(la, lo, 65, -19, 64.25, 65.75, 500000, 500000),  # ISN93
    2154: lambda la, lo: _lcc(la, lo, 46.5, 3, 49, 44, 700000, 6600000),       # Lambert-93
}


def project(epsg, lat, lon):
    return PROJECTIONS[epsg](lat, lon)
