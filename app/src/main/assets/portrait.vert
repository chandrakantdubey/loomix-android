attribute vec3 position;
attribute vec3 normal;
attribute vec3 closure;
attribute vec3 jaw;
attribute vec3 brow;
attribute float eye;
uniform vec4 pose;
uniform vec4 motion;
uniform vec2 scale;
varying vec3 p;
varying vec3 n;
varying vec3 world;
varying float eyeball;

mat2 rotate(float a) {
    return mat2(cos(a), sin(a), -sin(a), cos(a));
}

void main() {
    p = position;
    eyeball = eye;
    if (eye < -.5) {
        world = vec3(position.xy / scale, 0.);
        gl_Position = vec4(position.xy, .98, 1.);
        n = normal;
        return;
    }
    vec3 v = position + closure * pose.z + jaw * pose.w + brow * motion.z;
    v += vec3(0., 1.65, -.48);
    float weight = smoothstep(-1.2, -.15, v.y);
    mat2 tilt = rotate(pose.y * weight);
    mat2 turn = rotate(pose.x * weight);
    mat2 roll = rotate(motion.x * weight);
    v.yz = tilt * v.yz;
    v.xz = turn * v.xz;
    v.xy = roll * v.xy;
    n = normal;
    n.yz = tilt * n.yz;
    n.xz = turn * n.xz;
    n.xy = roll * n.xy;
    v.y += motion.y;
    world = v;
    gl_Position = vec4(v.xy * scale, -v.z * .35, 1.);
}
