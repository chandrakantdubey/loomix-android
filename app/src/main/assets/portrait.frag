#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif

varying mediump vec3 p;
varying mediump vec3 n;
varying mediump vec3 world;
varying mediump float eyeball;
varying mediump vec3 pixel;
uniform mediump vec4 motion;
uniform mediump vec4 pose;
uniform mediump vec4 focus;
const vec3 ice = vec3(.58,.93,1.);
const vec3 blue = vec3(.15,.63,.86);
const vec3 night = vec3(.02745,.03922,.05882);

float band(float x, float width) {
    return 1. - smoothstep(.0, width, abs(x));
}

void main() {
#ifndef CELLS
    if (eyeball < -.5) {
        vec2 uv = world.xy;
        float r = length(uv-vec2(0.,.14));
        float aura = 1.-smoothstep(.21,1.84,r);
        vec3 field = night + vec3(.066,.128,.183)*aura*aura;
        vec2 cell = uv*vec2(12.,10.) - vec2(0.,motion.w*.17);
        float seed = fract(sin(dot(floor(cell),vec2(17.81,41.7)))*971.34);
        float spark = band(length(fract(cell)-vec2(.5,seed)),.09);
        field += ice * step(.72,seed)*spark*aura*.58;
        field += blue * .11 * band(r-1.04,.23)*aura;
        gl_FragColor = vec4(field,1.);
        return;
    }
#endif
    vec3 N = normalize(n);
    vec3 L = normalize(vec3(-.54,.82,.82));
    float diffuse = max(0.,dot(L,N)*.59+.41);
    float rim = pow(max(0.,1.-abs(N.z)), 2.4);
    float shine = pow(max(0.,dot(N,normalize(L+vec3(0.,0.,1.)))),32.);
    float x = abs(p.x);
    float y = -p.y;
    float power = focus.z;
    vec3 color = vec3(.145,.197,.26) + vec3(.80,.793,.766)*diffuse
        + vec3(.04,.095,.145)*max(0.,N.x) + ice * rim * .59 + shine*.105;

    if (p.z > .95 && eyeball < .5) {
        float arch = .83 + 1.8*(x-.35)*(x-.35);
        float eyebrow = band(y-arch,.042)*smoothstep(.10,.18,x)*(1.-smoothstep(.39,.54,x));
        vec2 socket = vec2((x-.298)*.75,y-1.031+.12*(x-.28));
        color *= 1.-.73*eyebrow - .42*band(length(socket),.18);
        float upper = .994 + 1.65*(x-.29)*(x-.29) - .14*(x-.29);
        color *= 1.-.78*band(y-upper,.024)*band(x-.30,.208);
        float lips = band(y-1.61+.62*x*x,.11)*band(x,.255);
        color = mix(color,color*vec3(.67,.53,.62),lips);
        color *= 1.-.74*band(y-1.628+.84*x*x,.024)*band(x,.235);
        float inner = (1.-smoothstep(1.343,1.384,p.z+.9*x*x)) *
            (1.-smoothstep(.067,.129,abs(y-1.65))) * (1.-smoothstep(.14,.21,x));
        color = mix(color,vec3(.075,.085,.12),inner*smoothstep(.015,.12,pose.w));
    }
    float temple = smoothstep(.44,.65,x);
    float plate = y - .82*x*x + .8*p.z;
    if (eyeball > 1.5) {
        // Swept ceramic shell with inset channels.
        float channel = abs(fract(plate*4.1)-.5);
        float inlay = smoothstep(.32,.43,channel);
        color *= vec3(.78,.86,.92) + .08*inlay;
        color = mix(color, vec3(.055,.11,.17) + .56*blue*rim + shine*.24, band(channel,.057));
        color += ice * (.32+.35*power)*band(channel,.018);
    } else if (eyeball > .5) {
        vec2 pupil = vec2(p.x-sign(p.x)*.284 - .09*pose.x, p.y+1.03-.10*pose.y);
        pupil -= focus.xy * .027;
        float r = length(pupil);
        color = vec3(.84,.91,.96)*(.66+.32*N.z);
        vec3 iris = vec3(.015,.06,.105)+blue*band(r-.036,.021)*(.8+power*.3);
        iris += ice*band(r-.041,.007)*.53;
        color = mix(color,iris,1.-smoothstep(.050,.060,r));
        color *= .17+.83*smoothstep(.020,.027,r);
        color += ice*band(length(pupil-vec2(-.018,.021)),.012)*1.7;
    } else {
        float join = y-.20*x;
        float arc = y+.5*x-.53*p.z;
        color *= 1.-temple*.58*band(arc-1.06,.013);
        color += ice*temple*band(arc-1.035,.01)*.65;
        vec3 metal = vec3(.038,.073,.115) + vec3(.15,.22,.28)*diffuse + blue*rim + shine*.3;
        float neck = smoothstep(1.98,2.14,y)*(1.-smoothstep(.36,.60,x));
        color = mix(color,metal + ice*band(x-.245,.012)*.61,neck);
        float collar = smoothstep(2.34,2.36,join);
        float shell = smoothstep(2.58,2.62,join);
        color = mix(color,metal,collar);
        color = mix(color,vec3(.12,.20,.27) + vec3(.7,.74,.78)*diffuse + rim*ice,shell);
        color += ice*(band(join-2.37,.015)+.68*band(join-2.52,.012))*(.6+power);
        float emblem = length(vec2(p.x,y-2.90));
        color += ice * band(emblem-.109,.017) * (.77+power);
    }
    float opacity = (1.-smoothstep(2.90,3.27,y))*(1.-smoothstep(1.10,1.70,x));
#ifdef CELLS
    float side = step(abs(pixel.z),2.5);
    float seed = pixel.x;
    color *= 1.02-.22*side + (seed-.45)*(.10+.22*pixel.y);
    color += blue*pixel.y*step(.91,seed)*(.48+power*.47);
    color += ice*pixel.y*band(fract(.42*y-motion.w*.10)-.5,.062)*(.10+.26*power);
    opacity *= .98;
#else
    opacity *= smoothstep(.24,.86,focus.w);
    if (opacity < .01) discard;
#endif
    gl_FragColor = vec4(color,opacity);
}
