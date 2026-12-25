precision highp float;
varying vec3 p;
varying vec3 n;
varying vec3 world;
varying float eyeball;
uniform vec4 motion;
uniform vec4 pose;
const vec3 ice = vec3(.69,.94,1.);
const vec3 blue = vec3(.18,.56,1.);
const vec3 night = vec3(.0353,.0549,.0941);

float band(float x, float width) {
    return 1. - smoothstep(.0, width, abs(x));
}

void main() {
    if (eyeball < -.5) {
        vec2 uv = world.xy;
        float r = length(uv-vec2(0.,.16));
        float aura = 1.-smoothstep(.18,1.78,r);
        vec3 field = night + vec3(.028,.17,.39)*aura;
        vec2 cell = uv*vec2(18.,7.) - vec2(0.,motion.w*.25);
        float seed = fract(sin(dot(floor(cell),vec2(17.81,419.7)))*971.34);
        float spark = band(length(fract(cell)-vec2(.5,seed)),.11);
        field += blue * step(.8,seed)*spark*aura;
        float radius = length((uv-vec2(0.,-1.39))*vec2(1.,7.));
        field += blue * (.29*band(radius-.92,.026)+.16*band(radius-1.24,.018)+.21*band(radius,1.2));
        gl_FragColor = vec4(field,1.);
        return;
    }
    vec3 N = normalize(n);
    vec3 L = normalize(vec3(-.64,.88,.76));
    float light = dot(L,N);
    float diffuse = pow(max(0., .45+.55*light), 2.);
    float rim = pow(1.-abs(N.z), 2.);
    float sheen = pow(max(0.,dot(N, normalize(L+vec3(0.,0.,1.)))), 26.);
    vec3 color = vec3(.039,.117,.239) + diffuse * vec3(.62,.78,.89)
        + blue * (rim * .91 + .18*max(0.,N.x)) + ice * sheen * .26;
    float x = abs(p.x);
    float y = -p.y;
    if (p.z > .95) {
        float browLine = .829 + 1.6 * pow(abs(x-.352),2.) - motion.z*.019;
        float arch = band(y-browLine,.044) * smoothstep(.11,.19,x)*(1.-smoothstep(.39,.54,x));
        vec2 socket = vec2((x-.298)*.75, y-1.031+.12*(x-.28));
        color *= 1. - .7*arch - .35*band(length(socket),.174);
        float upper = .994 + 1.65*(x-.29)*(x-.29) - .14*(x-.29);
        color *= 1. - .75*band(y-upper,.022)*band(x-.30,.208);
        float lips = band(y-1.61+.62*x*x,.105)*band(x,.26);
        color = mix(color,color*vec3(.33,.52,.87),lips);
        color *= 1.-.72*band(y-1.628+.84*x*x,.023)*band(x,.235);
    }
    if (eyeball > .5 && eyeball < 1.5) {
        vec2 pupil = vec2(p.x-sign(p.x)*.284 - .08*pose.x, p.y+1.03-.08*pose.y);
        float r = length(pupil);
        color = ice*.74;
        color = mix(color, vec3(.03,.15,.28)+ice*band(r-.041,.013),
                    1.-smoothstep(.052,.063,r));
        color *= .18+.82*smoothstep(.019,.027,r);
        color += ice*band(length(pupil-vec2(-.018,.021)),.014)*2.;
    }
    // Fine light guides follow the temples and the high collar.
    float temple = smoothstep(.47,.7,x) + 1.-smoothstep(.13,.53,y);
    float trace = abs(fract((y+.57*x*x+.14*p.z)*19.)-.5);
    color += .21*blue*temple*band(trace,.16);
    float seam = y-.18*x;
    color = mix(color, blue*(rim+.06)+ice*(sheen*.2+.05*diffuse),
                smoothstep(2.24,2.27,seam));
    color += ice*(band(seam-2.25,.018)+.48*band(seam-2.30,.012));
    if (eyeball > 1.5) {
        float fibre = fract((p.x-.36*p.y+.43*p.z*p.z+.17*p.x*p.x)*35.);
        float glint = .1+.9*pow(max(0.,dot(N,normalize(vec3(.4,.7,.6)))),8.);
        color = blue*(.13+.16*diffuse+.8*rim)+ice*(.2*sheen+glint*band(fibre-.5,.26)*.47);
    }
    color += .17*ice*band(fract(y*.25-motion.w*.12)-.5,.035);
    color *= .965+.035*cos(gl_FragCoord.y*1.57);
    float opacity = (1.-smoothstep(2.75,3.41,y))*(1.-smoothstep(1.24,1.83,abs(world.x)));
    gl_FragColor = vec4(color,opacity*(.90-.29*rim));
}
