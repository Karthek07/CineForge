package com.cineforge.app.engine

/**
 * Colours of a second picture (overlay, transition, new place, HDR mix) brought into the film's own light, with the same
 * maths the video engine uses for the main track. [from]: 0 standard, 1 HLG, 2 HDR10 (PQ); [to]: 0 standard film,
 * 1 HDR film (light, 1.0 = 1000 nits, Rec.2020).
 */
object HdrColor {
    fun from(transfer: Int): Float = when (transfer) { 7 -> 1f; 6 -> 2f; else -> 0f }

    /** Normal white in an HDR film: 203 nits; HLG counts scene light, where that is 0.265. */
    fun white(transfer: Int?): Float = if (transfer == 6) 0.203f else 0.265f

    const val GLSL = """
uniform float uFrom;
uniform float uTo;
uniform float uFilmWhite;
vec3 hlgLight(vec3 c) { return mix((exp((c - 0.55991073) / 0.17883277) + 0.28466892) / 12.0, c * c / 3.0, step(c, vec3(0.5))); }
vec3 pqLight(vec3 c) { vec3 t = pow(clamp(c, 0.0, 1.0), vec3(1.0 / 78.84375)); return pow(max(t - 0.8359375, 0.0) / (18.8515625 - 18.6875 * t), vec3(1.0 / 0.1593017578125)); }
vec3 to709(vec3 c) { return vec3(dot(c, vec3(1.660491, -0.587641, -0.072850)), dot(c, vec3(-0.124550, 1.132900, -0.008349)), dot(c, vec3(-0.018151, -0.100579, 1.118730))); }
vec3 to2020(vec3 c) { return vec3(dot(c, vec3(0.6274, 0.3293, 0.0433)), dot(c, vec3(0.0691, 0.9195, 0.0114)), dot(c, vec3(0.0164, 0.0880, 0.8956))); }
float shoulder(float n) {                                   // nits of an HDR10 picture on a 500 nit screen
  n = clamp(n, 0.0, 1000.0);
  float h12 = 312.5; float x2 = 687.5; float y2 = 468.75; float m1 = 0.3; float m3 = 0.1; float m2 = 0.2;
  if (n < 375.0) return n;
  if (n < x2) { float t = (n - 375.0) / h12; return (375.0 * (1.0 + 2.0 * t) + h12 * m1 * t) * (1.0 - t) * (1.0 - t) + (y2 * (3.0 - 2.0 * t) + h12 * m2 * (t - 1.0)) * t * t; }
  float t = (n - x2) / h12; return (y2 * (1.0 + 2.0 * t) + h12 * m2 * t) * (1.0 - t) * (1.0 - t) + (500.0 * (3.0 - 2.0 * t) + h12 * m3 * (t - 1.0)) * t * t;
}
vec3 intoFilm(vec3 c) {
  if (uTo < 0.5) {
    if (uFrom < 0.5) return c;
    vec3 l;
    if (uFrom < 1.5) { l = hlgLight(c); l *= pow(max(dot(l, vec3(0.2627, 0.6780, 0.0593)), 1e-6), 0.0735674); }
    else { l = pqLight(c) * 10000.0; float g = max(l.g, 1e-4); l *= shoulder(g) / g / 500.0; }
    return pow(clamp(to709(l), 0.0, 1.0), vec3(1.0 / 2.2));
  }
  if (uFrom < 0.5) return to2020(pow(max(c, 0.0), vec3(2.2)) * uFilmWhite);
  return uFrom < 1.5 ? hlgLight(c) : pqLight(c) * 10.0;
}
"""
}
