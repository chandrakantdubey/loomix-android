attribute vec3 position;
attribute vec3 normal;
attribute float joint;
#ifdef CELLS
attribute vec4 corner;
#endif
uniform mediump vec4 pose;   // yaw, pitch, blink, playback envelope
uniform mediump vec4 motion; // roll, breath, attention, time
uniform vec4 camera;         // orbit, elevation, zoom, cell size
uniform mediump vec4 focus;  // eyes, light, assembly
uniform vec2 scale;

varying mediump vec3 p;
varying mediump vec3 n;
varying mediump float part;
varying mediump vec3 pixel;

mat2 rotate(float a) {
    return mat2(cos(a), sin(a), -sin(a), cos(a));
}

void main() {
    part = joint;
    p = position;
    pixel = vec3(0.);
    if (joint < -.5) {
        p.xy /= scale;
        gl_Position = vec4(position.xy, .98, 1.);
        n = normal;
        return;
    }
    vec3 v = position;
    vec3 N = normal;
    float head = joint < 1.5 ? 1. : (joint < 2.5 ? smoothstep(-1.,-.30,v.y) : 0.);
    float shoulder = smoothstep(.43,1.27,abs(v.x)) * (1.-head);
    float lift = shoulder * (.027*sin(motion.w*1.4 + sign(v.x)) + motion.y*.76);
    v.y += lift;
    N.xy = rotate(sign(v.x)*lift)*N.xy;
#ifdef CELLS
    float seed = fract(sin(dot(position,vec3(22.13,72.21,14.87))) * 1387.);
    vec3 tangent = normalize(cross(abs(N.y) > .97 ? vec3(0.,0.,1.) : vec3(0.,1.,0.), N));
    vec3 bitangent = cross(N,tangent);
    float phase = smoothstep(seed*.32, .68 + seed*.32, focus.w);
    float peripheral = max(smoothstep(.78,1.55,abs(v.x)), smoothstep(1.20,1.91,-v.y));
    float drift = sin(motion.w*1.8 + 6.*v.y + 19.*seed);
    float loose = smoothstep(.91,1.,seed) * (.28 + peripheral);
    float scatter = 1.-phase;
    float depth = .007 + loose*(.14+.11*drift+.105*pose.w);
    v += N * depth + tangent * (loose * .073 * drift);
    v += scatter * (N * (1.+seed) + vec3(sin(19.*seed)*1.3, 2.4*seed-1.2, cos(31.*seed)));
    float size = camera.w * (.38+.36*seed) * mix(.38,1.,phase);
    v += size * (corner.x*tangent + corner.y*bitangent + corner.z*N*.74);
    pixel = vec3(seed, loose, corner.w);
#endif
    mat2 tilt = rotate(pose.y * head);
    mat2 turn = rotate(pose.x * head);
    mat2 roll = rotate(motion.x * head);
    v.y += .32;
    v.yz = tilt * v.yz;
    v.xz = turn * v.xz;
    v.xy = roll * v.xy;
    v.y -= .32;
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
    v.y -= .52*(camera.z-1.);
    gl_Position = vec4(v.xy * scale * camera.z, -v.z * .27, 1.);
}
