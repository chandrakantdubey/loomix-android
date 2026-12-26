#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying mediump vec3 p;
varying mediump vec3 n;
varying mediump float part;
varying mediump vec3 pixel;
uniform mediump vec4 motion;
uniform mediump vec4 pose;
uniform mediump vec4 focus;
uniform mediump float spread;

const vec3 night = vec3(.00784,.01569,.03529);
const vec3 ice = vec3(.60,.93,1.);
const vec3 cyan = vec3(.055,.75,1.);
const vec3 blue = vec3(.035,.33,.72);

float band(float x, float width) {
    return 1. - smoothstep(0., width, abs(x));
}

float hash(vec2 v) {
    vec3 q = fract(v.xyx * vec3(.1031,.1030,.0973));
    q += dot(q,q.yzx+33.33);
    return fract((q.x+q.y)*q.z);
}

#ifndef CELLS
vec3 atmosphere(vec2 uv) {
    float r = length(uv - vec2(0.,.21));
    float fade = 1.-smoothstep(1.08,1.83,length(uv));
    float halo = band(r-1.03,.83);
    vec2 grid = uv*vec2(10.,8.) - vec2(0.,motion.w*.23);
    float seed = hash(floor(grid));
    float dotLight = band(length(fract(grid) - vec2(.17+.65*seed,.5)),.10);
    float energy = .65 + focus.z*.45 + pose.w*.4;
    return night + fade * energy * (blue * halo * .29 + ice * step(.69,seed)*dotLight*.69);
}

// Light lives in the curved visor's rest coordinates and follows every head turn.
vec3 display(vec2 uv, vec3 glass) {
    vec2 gaze = focus.xy * vec2(.115,.088);
    vec2 lens = uv - gaze;
    float eye = abs(lens.x) - .345;
    float height = mix(.158+.082*motion.z,.014,pose.z);
    float width = mix(.077,.115,pose.z);
    vec2 q = vec2(eye,lens.y-.522 - eye*(motion.z-.26));
    float d = length(q / vec2(width,height));
    float core = 1.-smoothstep(.78,1.02,d);
    float halo = band(length(q*vec2(1.,.70)),.32);
    vec3 light = cyan*halo*halo*(.44 + focus.z*.54) + blue*band(d-1.,.84)*.65;
    light += mix(cyan,ice,clamp(.57+3.*q.y,0.,1.))*core;
    light += ice*band(d-.88,.17)*.46;
    light += ice*band(length(q-vec2(-.017,.082)),.043)*core*.46;

    // The arc opens into a column of light per sample along the voice trace.
    float column = floor(uv.x/.050+.5);
    float x = column*.050;
    float wave = .58 + .29*sin(column*1.8+motion.w*12.) + .13*cos(column*.72-motion.w*17.);
    float taper = 1.-smoothstep(.04,.36+.11*spread,abs(x));
    float level = .013 + pose.w*wave*taper*.43;
    float arc = uv.y-.055-.69*x*x;
    float segment = 1.-smoothstep(.011,.019,abs(uv.x-x));
    float signal = (1.-smoothstep(level*.66,level+.009,abs(arc)))*segment*taper;
    light += ice*signal*(.86+pose.w) + cyan*band(arc,.08+level)*taper*(.14+pose.w*.6);
    return glass + light;
}
#endif

void main() {
#ifndef CELLS
    if (part < -.5) {
        gl_FragColor = vec4(atmosphere(p.xy),1.);
        return;
    }
#endif
    float x = abs(p.x);
    float y = p.y;
    float power = focus.z;
    vec3 N = normalize(n);
    vec3 L = normalize(vec3(-.64,.79,.48));
    float diffuse = max(0.,dot(N,L)*.57+.43);
    float rim = pow(1.-min(abs(N.z),1.),2.4);
    float shine = pow(max(0.,dot(N,normalize(L+vec3(0.,0.,1.)))),36.);
    float sweep = band(fract(y*.42-motion.w*.096)-.5,.056);
    vec3 metal = vec3(.03,.07,.12) + vec3(.23,.36,.48)*diffuse + cyan*rim*.53;
    vec3 ceramic = vec3(.065,.16,.254) + vec3(.71,.76,.78)*diffuse*diffuse +
        ice*(rim*.84+shine*.37) + blue*max(0.,N.x)*.34;
    vec3 color = ceramic;
    float fade = smoothstep(1.20,1.81,-y + .10*x*x);
    float opacity = (1.-fade) * (1.-smoothstep(1.27,1.78,x));
#ifdef CELLS
    float seed = pixel.x;
    float edge = step(abs(pixel.z),2.5);
    float energy = step(.87,seed)*(.46+.31*power) + sweep*.31;
    color = ceramic * (.58+.54*seed-.23*edge) + cyan * energy;
    color += ice * pixel.y*(.30+pose.w*.26);
    opacity = mix(opacity,1.,pixel.y*.39) * (.47+.50*seed);
    opacity *= 1.-smoothstep(1.61,1.86,max(x,-y));
#else
    if (part < .5) {
        // Superellipse inset, wrapped around the shell and lifted at the temples.
        vec2 v = vec2(x/.85, (y-.475-.16*x*x)/.716);
        float boundary = length(v*v);
        float mask = max(boundary - 1., .29-p.z);
        float seam = y - .50*x + .31*p.z;
        color = mix(color,metal,band(seam-.87,.022)*smoothstep(.59,.82,x));
        color *= 1.-.55*band(y+.37-.56*x*x,.015);
        color += cyan*band(y+.34-.56*x*x,.009);
        vec3 glass = vec3(.005,.024,.056) + blue*(.08*diffuse+.16*rim+.12*shine);
        glass += blue * (.09 * band(y-.94+.27*p.x,.24) + .09*sweep);
        glass += cyan * .07 * band(fract(y*36.)-.5,.20);
        if (mask < -.02) color = display(p.xy, glass);
        color = mix(color,vec3(.014,.064,.12),band(mask-.012,.081));
        color += cyan*band(mask+.045,.093)*(.48+.38*power);
        color += ice*band(mask+.044,.016)*.96;
    } else if (part < 1.5) {
        float dial = length(vec2(p.y-.41,p.z+.04));
        color = mix(metal,ceramic,smoothstep(.17,.22,dial));
        color *= .44+.56*smoothstep(.96,1.,x);
        color += ice*band(dial-.168,.024)*(.77+power);
        color += cyan*(band(dial,.125)+band(x-1.019,.018))*(.64+power);
    } else if (part < 2.5) {
        float helix = y + .17*cos(6.*p.x);
        color = metal*.48 + cyan*band(fract(helix*9.)-.5,.13)*(.34+power);
        color += ice*band(x-.258,.028)*.65 + blue*band(x,.18)*power;
    } else if (part < 3.5) {
        float arch = y+.32*(1.-sqrt(x*x+.01));
        color = metal*.40 + ceramic*.14;
        color += cyan*band(arch+1.08,.016)*.82;
        float emblem = length(vec2(p.x,y+1.45));
        color += ice*band(emblem-.12,.021) + cyan*band(emblem,.109)*(.86+pose.w);
        color += blue*band(emblem,.30)*(.37+power);
    } else if (part < 4.5) {
        color += cyan*band(x-1.32+.32*(y+1.32),.018);
    } else {
        color = metal + ice*band(y+.27*p.z+.897,.024)*(.54+power);
    }
    // Fine rows of projected light dissolve into free cells toward the shoulders.
    float film = part > 1.5 ? 1. : smoothstep(.92,1.22,y);
    float scan = band(fract(39.*y)-.5,.28);
    color *= 1.-film*(.19+.26*scan);
    color += film*(blue*.18 + cyan*sweep*.24);
    opacity *= smoothstep(.26,.89,focus.w);
    if (opacity < .01) discard;
#endif
    gl_FragColor = vec4(color,opacity);
}
