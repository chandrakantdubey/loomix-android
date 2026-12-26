attribute vec3 position;
attribute vec3 normal;
attribute vec3 closure;
attribute vec3 jaw;
attribute vec3 brow;
attribute float eye;
#ifdef CELLS
attribute vec4 corner;
#endif

uniform mediump vec4 pose;   // yaw, pitch, blink, jaw
uniform mediump vec4 motion; // roll, breath, brow, time
uniform vec4 camera; // orbit, elevation, zoom, cell size
uniform mediump vec4 focus;  // eyes, attention, assembly
uniform vec2 scale;
uniform float spread;

varying mediump vec3 p;
varying mediump vec3 n;
varying mediump vec3 world;
varying mediump float eyeball;
varying mediump vec3 pixel;

mat2 rotate(float a) {
    return mat2(cos(a), sin(a), -sin(a), cos(a));
}

void main() {
    p = position;
    eyeball = eye;
    pixel = vec3(0.);
    if (eye < -.5) {
        world = vec3(position.xy / scale, 0.);
        gl_Position = vec4(position.xy, .98, 1.);
        n = normal;
        return;
    }
    vec3 v = position + closure * pose.z + jaw * pose.w + brow * motion.z;
    // Bend the mouth corners and project rounded lips on the mesh and attached cells.
    float mouth = (1. - smoothstep(.16,.32,abs(position.x))) *
        (1. - smoothstep(.06,.17,abs(position.y+1.61))) * smoothstep(.99,1.20,position.z);
    v.x += position.x * mouth * .22 * spread;
    v.z += mouth * .046 * max(0.,-spread);
    // Seat the lower shell against the nape during turns.
    if (eye > 1.5) v.z += .45 * smoothstep(1.17,1.78,-v.y) * (1.-smoothstep(-.23,.0,v.z));
    vec3 N = normalize(normal);
    // A rotating head, blended neck and two independent clavicle pivots.
    float head = smoothstep(-2.60, -1.87, position.y);
    float shoulder = (1. - head) * smoothstep(.36, 1.32, abs(v.x));
    float side = sign(v.x);
    float clavicle = shoulder * (.021*sin(motion.w*1.4 + side) + motion.y*.7);
    v.y += clavicle;
    N.xy = rotate(side*clavicle)*N.xy;
    v += vec3(0., 1.65, -.48);

#ifdef CELLS
    float seed = fract(sin(dot(position,vec3(22.13,72.21,14.87))) * 1387.);
    vec3 tangent = normalize(cross(abs(N.y) > .97 ? vec3(0.,0.,1.) : vec3(0.,1.,0.), N));
    vec3 bitangent = cross(N,tangent);
    float phase = clamp((focus.w - seed * .24) / .76, 0., 1.);
    float scatter = (1.-phase)*(1.-phase);
    float feature = smoothstep(.41,.71,abs(v.x)) + 1.-smoothstep(.15,.56,-position.y);
    float edge = max(clamp(feature,0.,1.), 1.-head);
    float wave = sin(motion.w*1.95 + 7.*v.y + 12.*seed);
    float lift = edge*(.005+.008*wave) + edge*step(.964,seed)*(.017+.015*wave);
    v += N*(lift+.002) + scatter * (N * (1.+seed) +
        vec3(sin(19.*seed)*1.3, 2.4*seed-1.2, cos(31.*seed)));
    float size = camera.w * mix(.68,1.,edge) * mix(.45,1.,phase);
    v += size * (corner.x*tangent + corner.y*bitangent + corner.z*N*.66);
    pixel = vec3(seed, edge, corner.w);
#endif

    mat2 tilt = rotate(pose.y * head);
    mat2 turn = rotate(pose.x * head);
    mat2 roll = rotate(motion.x * head);
    // Pivot at the neck. Keep the inspection camera independent of head tracking.
    v.y += .25;
    v.yz = tilt * v.yz;
    v.xz = turn * v.xz;
    v.xy = roll * v.xy;
    v.y -= .25;
    N.yz = tilt * N.yz;
    N.xz = turn * N.xz;
    N.xy = roll * N.xy;
    v.y += motion.y * (.78 + head*.22);
    mat2 orbit = rotate(camera.x);
    mat2 elevation = rotate(camera.y);
    v.xz = orbit * v.xz;
    v.yz = elevation * v.yz;
    N.xz = orbit * N.xz;
    N.yz = elevation * N.yz;
    n = N;
    world = v;
    v.y -= .52*(camera.z-1.);
    gl_Position = vec4(v.xy * scale * camera.z, -v.z * .27, 1.);
}
