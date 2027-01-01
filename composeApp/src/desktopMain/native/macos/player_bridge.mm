#import <Cocoa/Cocoa.h>
#import <IOKit/IOKitLib.h>
#import <IOKit/hidsystem/ev_keymap.h>
#import <MediaPlayer/MediaPlayer.h>
#define GL_SILENCE_DEPRECATION
#import <OpenGL/OpenGL.h>
#import <OpenGL/gl3.h>
#import <QuartzCore/QuartzCore.h>
#import <WebKit/WebKit.h>
#import <UniformTypeIdentifiers/UniformTypeIdentifiers.h>

#include <jni.h>
#include <mpv/client.h>
#include <mpv/render.h>
#include <mpv/render_gl.h>

#include <atomic>
#include <chrono>
#include <clocale>
#include <cmath>
#include <cstdio>
#include <dlfcn.h>
#include <mutex>
#include <string>
#include <vector>

#ifndef NX_SUBTYPE_AUX_CONTROL_BUTTONS
#define NX_SUBTYPE_AUX_CONTROL_BUTTONS 8
#endif

#ifndef NX_KEYTYPE_PLAY
#define NX_KEYTYPE_PLAY 16
#endif

#ifndef NX_KEYTYPE_NEXT
#define NX_KEYTYPE_NEXT 17
#endif

#ifndef NX_KEYTYPE_PREVIOUS
#define NX_KEYTYPE_PREVIOUS 18
#endif

#ifndef NX_KEYTYPE_FAST
#define NX_KEYTYPE_FAST 19
#endif

#ifndef NX_KEYTYPE_REWIND
#define NX_KEYTYPE_REWIND 20
#endif

static constexpr double kMaxVolumePercent = 200.0;

@class PlayerMetalView;
@class MpvWebPlayer;
@class NuvioPlayerOpenGLLayer;

@interface PlayerMetalView : NSView
- (double)edrMax;
- (double)hdrTargetPeakNits;
- (CGSize)drawableSize;
- (void)updateMetalLayerLayout;
- (void)refreshMetalLayerEdrState;
- (void)configureExtendedDynamicRange:(BOOL)enabled primaries:(NSString *)primaries targetPeakNits:(double)targetPeakNits;
- (BOOL)createMpvRenderContext:(mpv_handle *)mpv error:(NSString **)error;
- (void)destroyMpvRenderContext;
- (void)scheduleRenderUpdate;
- (void)setFullscreenTransitionActive:(BOOL)active;
@end

@interface NuvioMainThreadPriorityLock : NSObject
- (void)beforeLocking;
- (void)afterLocked;
@end

@interface NuvioPlayerOpenGLLayer : CAOpenGLLayer
@property(nonatomic, assign, getter=isNuvioLiveResize) BOOL nuvioLiveResize;
@property(nonatomic, assign, readonly) GLint bufferDepth;
- (instancetype)initWithOwner:(PlayerMetalView *)owner;
- (void)setMpvRenderContext:(mpv_render_context *)renderContext;
- (void)clearMpvRenderContext;
- (void)requestRender;
- (void)requestRenderForced:(BOOL)force;
- (void)lockAndSetContext;
- (void)unlockContext;
@end

@interface PlayerScriptHandler : NSObject <WKScriptMessageHandler>
@property(nonatomic, weak) MpvWebPlayer *player;
@end

@interface PlayerControlsWebView : WKWebView
@end

@implementation PlayerControlsWebView

- (BOOL)isTitleBarPoint:(NSPoint)point {
    NSWindow *window = self.window;
    if (!window
        || !(window.styleMask & NSWindowStyleMaskTitled)
        || !(window.styleMask & NSWindowStyleMaskFullSizeContentView)
        || (window.styleMask & NSWindowStyleMaskFullScreen)) {
        return NO;
    }
    NSRect boundsInWindow = [self convertRect:self.bounds toView:nil];
    return NSPointInRect(point, boundsInWindow)
        && point.y >= NSMaxY(window.contentLayoutRect);
}

- (NSView *)hitTest:(NSPoint)point {
    NSView *view = [super hitTest:point];
    NSPoint pointInWindow = [self.superview convertPoint:point toView:nil];
    return view && [self isTitleBarPoint:pointInWindow] ? self : view;
}

- (void)mouseDown:(NSEvent *)event {
    if ([self isTitleBarPoint:event.locationInWindow]) {
        [self.window performWindowDragWithEvent:event];
        return;
    }
    [super mouseDown:event];
}

@end

static jstring javaStringFromNSString(JNIEnv *env, NSString *value) {
    NSUInteger length = value.length;
    std::vector<unichar> characters(length);
    [value getCharacters:characters.data() range:NSMakeRange(0, length)];
    return env->NewString(reinterpret_cast<const jchar *>(characters.data()), (jsize)length);
}

@interface MpvWebPlayer : NSObject
- (instancetype)initWithHostView:(NSView *)hostView
                       sourceUrl:(NSString *)sourceUrl
                    headerLines:(NSArray<NSString *> *)headerLines
                     lavfOptions:(NSString *)lavfOptions
                   playWhenReady:(BOOL)playWhenReady
                initialPositionMs:(long long)initialPositionMs
          initialProgressFraction:(float)initialProgressFraction
                      controlsUrl:(NSString *)controlsUrl
                   decoderPriority:(int)decoderPriority
                           javaVm:(JavaVM *)javaVm
                        eventSink:(jobject)eventSink
                      eventMethod:(jmethodID)eventMethod
                        logMethod:(jmethodID)logMethod;
- (void)shutdown;
- (void)updateControlsJson:(NSString *)controlsJson;
- (void)sendSeekPreviewJson:(NSString *)payloadJson;
- (void)requestFocus;
- (void)beginWindowDrag;
- (void)reparentSurfaceToHostView:(NSView *)hostView;
- (void)setPaused:(BOOL)paused;
- (BOOL)isPaused;
- (void)seekToMilliseconds:(long long)positionMs;
- (void)seekByMilliseconds:(long long)offsetMs;
- (void)setSpeed:(double)speed;
- (double)speed;
- (void)setVolume:(double)level;
- (double)volume;
- (void)setResizeMode:(int)mode;
- (long long)durationMs;
- (long long)positionMs;
- (long long)bufferedPositionMs;
- (BOOL)isLoading;
- (BOOL)isEnded;
- (NSString *)audioTracksJson;
- (NSString *)subtitleTracksJson;
- (void)selectAudioTrackId:(int)trackId;
- (void)setAudioLanguages:(NSString *)languages;
- (void)selectSubtitleTrackId:(int)trackId;
- (void)addSubtitleUrl:(NSString *)url;
- (void)removeExternalSubtitles;
- (void)removeExternalSubtitlesAndSelect:(int)trackId;
- (void)setSubtitleDelayMs:(int)delayMs;
- (void)setSubtitleVisible:(BOOL)visible;
- (void)applySubtitleStyleWithTextColor:(NSString *)textColor
                        backgroundColor:(NSString *)backgroundColor
                            outlineColor:(NSString *)outlineColor
                             outlineSize:(double)outlineSize
                                    bold:(BOOL)bold
                                fontSize:(double)fontSize
                                  subPos:(int)subPos
                               useLibass:(BOOL)useLibass
                                stripSdh:(BOOL)stripSdh;
- (void)syncSubtitleTrackOverride;
- (void)applySubtitleAppearanceWithFont:(NSString *)font
                              fontsDir:(NSString *)fontsDir
                           shadowColor:(NSString *)shadowColor
                          shadowOffset:(double)shadowOffset
                            shadowBlur:(double)shadowBlur;
- (void)handleScriptMessage:(NSDictionary *)message;
- (void)startMpvEventDrain;
- (void)applyVolumeSplit:(double)percent;
- (void)scheduleMpvEventDrain;
- (void)drainMpvEvents;
- (void)stopMpvEventDrain;
- (void)focusControlsWebViewIfNeeded;
- (void)layoutNativeSubviews;
- (void)dispatchMediaKeyPlayerEvent:(NSString *)type;
- (void)activateRemoteCommands;
- (void)deactivateRemoteCommands;
- (void)setNowPlayingArtworkUrlString:(NSString *)urlString;
- (void)setNowPlayingTitle:(NSString *)title subtitle:(NSString *)subtitle artworkUrl:(NSString *)artworkUrl;
- (void)updateNowPlayingWithTitle:(NSString *)title
                         duration:(double)duration
                         position:(double)position
                           paused:(BOOL)paused
                            speed:(double)speed;
- (void)layoutControlsWebViewToBounds:(NSRect)bounds immediate:(BOOL)immediate;
- (void)hostViewBoundsDidChange:(NSNotification *)notification;
- (void)hostViewFrameDidChange:(NSNotification *)notification;
- (void)windowWillEnterFullScreen:(NSNotification *)notification;
- (void)windowDidEnterFullScreen:(NSNotification *)notification;
- (void)windowWillExitFullScreen:(NSNotification *)notification;
- (void)windowDidExitFullScreen:(NSNotification *)notification;
- (void)activateFullscreenTransitionWithReason:(NSString *)reason;
- (void)beginFullscreenTransitionWithReason:(NSString *)reason;
- (void)finishFullscreenTransitionWithReason:(NSString *)reason;
- (void)handleFullscreenTransitionTimer:(NSTimer *)timer;
- (void)schedulePostResizeRefreshWithReason:(NSString *)reason;
- (void)handleResizeSettleTimer:(NSTimer *)timer;
- (void)scheduleControlsResizeEnded;
- (void)handleControlsResizeEndTimer:(NSTimer *)timer;
- (void)beginWindowTrackingWithEdge:(NSInteger)edge;
- (void)trackWindowToMouse:(NSPoint)mouse;
- (void)endWindowTracking;
- (BOOL)isNativeLiveResize;
- (void)configureHdrForCurrentScreenWithReason:(NSString *)reason force:(BOOL)force;
- (void)applyHdrForPolledGamma:(NSString *)gamma primaries:(NSString *)primaries reason:(NSString *)reason force:(BOOL)force;
- (NSEvent *)handlePlayerKeyEvent:(NSEvent *)event;
@end

typedef CFDictionaryRef (*CoreDisplayCreateInfoDictionaryFn)(CGDirectDisplayID displayId);

static void setBoolWithSelector(id target, NSString *selectorName, BOOL value) {
    SEL selector = NSSelectorFromString(selectorName);
    if (!target || !selector || ![target respondsToSelector:selector]) {
        return;
    }
    typedef void (*Setter)(id, SEL, BOOL);
    Setter setter = (Setter)[target methodForSelector:selector];
    setter(target, selector, value);
}

static double doubleWithSelector(id target, NSString *selectorName, double fallback) {
    SEL selector = NSSelectorFromString(selectorName);
    if (!target || !selector || ![target respondsToSelector:selector]) {
        return fallback;
    }
    typedef double (*Getter)(id, SEL);
    Getter getter = (Getter)[target methodForSelector:selector];
    return getter(target, selector);
}

static BOOL setLayerColorSpace(CALayer *layer, CGColorSpaceRef colorSpace) {
    SEL selector = NSSelectorFromString(@"setColorspace:");
    if (!layer || !colorSpace || ![layer respondsToSelector:selector]) {
        return NO;
    }
    typedef void (*Setter)(id, SEL, CGColorSpaceRef);
    Setter setter = (Setter)[layer methodForSelector:selector];
    setter(layer, selector, colorSpace);
    return YES;
}

static BOOL setLayerEdrMetadata(CALayer *layer, double minNits, double maxNits, double opticalOutputScale) {
    if (!layer || maxNits <= 0.0) {
        return NO;
    }

    Class edrMetadataClass = NSClassFromString(@"CAEDRMetadata");
    SEL selector = NSSelectorFromString(@"HDR10MetadataWithMinLuminance:maxLuminance:opticalOutputScale:");
    if (!edrMetadataClass || ![edrMetadataClass respondsToSelector:selector]) {
        return NO;
    }

    typedef id (*Factory)(id, SEL, float, float, float);
    Factory factory = (Factory)[edrMetadataClass methodForSelector:selector];
    id metadata = factory(edrMetadataClass, selector, (float)minNits, (float)maxNits, (float)opticalOutputScale);
    if (!metadata) {
        return NO;
    }

    SEL setterSelector = NSSelectorFromString(@"setEDRMetadata:");
    if (![layer respondsToSelector:setterSelector]) {
        return NO;
    }
    typedef void (*Setter)(id, SEL, id);
    Setter setter = (Setter)[layer methodForSelector:setterSelector];
    setter(layer, setterSelector, metadata);
    return YES;
}

static void clearLayerEdrMetadata(CALayer *layer) {
    SEL selector = NSSelectorFromString(@"setEDRMetadata:");
    if (!layer || ![layer respondsToSelector:selector]) {
        return;
    }
    typedef void (*Setter)(id, SEL, id);
    Setter setter = (Setter)[layer methodForSelector:selector];
    setter(layer, selector, nil);
}

static CGColorSpaceRef copyPqColorSpaceForPrimaries(NSString *primaries) {
    NSString *normalized = [[primaries ?: @"" lowercaseString] stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
    CFStringRef name = [normalized isEqualToString:@"display-p3"]
        ? kCGColorSpaceDisplayP3_PQ
        : kCGColorSpaceITUR_2100_PQ;
    return CGColorSpaceCreateWithName(name);
}

static NSString *diagnosticSize(CGSize size) {
    return [NSString stringWithFormat:@"%0.0fx%0.0f", size.width, size.height];
}

static NSString *diagnosticRect(NSRect rect) {
    return [NSString stringWithFormat:
        @"%0.0fx%0.0f@%0.0f,%0.0f",
        rect.size.width,
        rect.size.height,
        rect.origin.x,
        rect.origin.y
    ];
}

static CGDirectDisplayID displayIdForScreen(NSScreen *screen) {
    NSNumber *screenNumber = screen.deviceDescription[@"NSScreenNumber"];
    return screenNumber ? (CGDirectDisplayID)screenNumber.unsignedIntValue : CGMainDisplayID();
}

static double edrMaxForScreen(NSScreen *screen) {
    NSScreen *targetScreen = screen ?: NSScreen.mainScreen;
    double maxValue = doubleWithSelector(
        targetScreen,
        @"maximumPotentialExtendedDynamicRangeColorComponentValue",
        1.0
    );
    if (!std::isfinite(maxValue) || maxValue <= 0.0) {
        return 1.0;
    }
    return maxValue;
}

static CoreDisplayCreateInfoDictionaryFn coreDisplayInfoDictionaryFn(void) {
    static BOOL didLookup = NO;
    static CoreDisplayCreateInfoDictionaryFn fn = nullptr;
    if (!didLookup) {
        didLookup = YES;
        void *handle = dlopen(
            "/System/Library/Frameworks/CoreDisplay.framework/CoreDisplay",
            RTLD_LAZY | RTLD_LOCAL
        );
        fn = (CoreDisplayCreateInfoDictionaryFn)dlsym(
            handle ?: RTLD_DEFAULT,
            "CoreDisplay_DisplayCreateInfoDictionary"
        );
    }
    return fn;
}

static double doubleFromCoreDisplayValue(CFTypeRef value) {
    if (!value) {
        return 0.0;
    }
    CFTypeID typeId = CFGetTypeID(value);
    if (typeId == CFNumberGetTypeID()) {
        double result = 0.0;
        if (CFNumberGetValue((CFNumberRef)value, kCFNumberDoubleType, &result)) {
            return result;
        }
        return 0.0;
    }
    if (typeId == CFDictionaryGetTypeID()) {
        CFDictionaryRef dictionary = (CFDictionaryRef)value;
        double directPeak = doubleFromCoreDisplayValue(
            CFDictionaryGetValue(dictionary, CFSTR("NonReferencePeakHDRLuminance"))
        );
        if (directPeak > 0.0) {
            return directPeak;
        }
        return doubleFromCoreDisplayValue(
            CFDictionaryGetValue(dictionary, CFSTR("DisplayBacklight"))
        );
    }
    return 0.0;
}

static double coreDisplayPeakNitsForScreen(NSScreen *screen) {
    CoreDisplayCreateInfoDictionaryFn fn = coreDisplayInfoDictionaryFn();
    if (!fn) {
        return 0.0;
    }
    CFDictionaryRef info = fn(displayIdForScreen(screen ?: NSScreen.mainScreen));
    if (!info) {
        return 0.0;
    }
    double peak = doubleFromCoreDisplayValue(info);
    CFRelease(info);
    if (!std::isfinite(peak) || peak < 100.0 || peak > 10000.0) {
        return 0.0;
    }
    return peak;
}

static double fixedPointNitsFromRegistryValue(CFTypeRef value) {
    if (!value || CFGetTypeID(value) != CFNumberGetTypeID()) {
        return 0.0;
    }
    double raw = 0.0;
    if (!CFNumberGetValue((CFNumberRef)value, kCFNumberDoubleType, &raw) || raw <= 0.0) {
        return 0.0;
    }
    double nits = raw / 65536.0;
    if (!std::isfinite(nits) || nits < 100.0 || nits > 10000.0) {
        return 0.0;
    }
    return nits;
}

static double ioRegistryPeakNits(void) {
    CFMutableDictionaryRef matching = IOServiceMatching("IOMobileFramebufferShim");
    if (!matching) {
        return 0.0;
    }

    io_iterator_t iterator = IO_OBJECT_NULL;
    kern_return_t result = IOServiceGetMatchingServices(MACH_PORT_NULL, matching, &iterator);
    if (result != KERN_SUCCESS || iterator == IO_OBJECT_NULL) {
        return 0.0;
    }

    double peak = 0.0;
    io_object_t service = IO_OBJECT_NULL;
    while ((service = IOIteratorNext(iterator)) != IO_OBJECT_NULL) {
        CFTypeRef indicatorCap = IORegistryEntryCreateCFProperty(
            service,
            CFSTR("IOMFBIndicatorNitsCap"),
            kCFAllocatorDefault,
            0
        );
        peak = fmax(peak, fixedPointNitsFromRegistryValue(indicatorCap));
        if (indicatorCap) {
            CFRelease(indicatorCap);
        }

        CFTypeRef rtplcCap = IORegistryEntryCreateCFProperty(
            service,
            CFSTR("RTPLCBLNitsCap"),
            kCFAllocatorDefault,
            0
        );
        peak = fmax(peak, fixedPointNitsFromRegistryValue(rtplcCap));
        if (rtplcCap) {
            CFRelease(rtplcCap);
        }

        CFTypeRef backlightCap = IORegistryEntryCreateCFProperty(
            service,
            CFSTR("BLNitsCap"),
            kCFAllocatorDefault,
            0
        );
        peak = fmax(peak, fixedPointNitsFromRegistryValue(backlightCap));
        if (backlightCap) {
            CFRelease(backlightCap);
        }

        IOObjectRelease(service);
    }
    IOObjectRelease(iterator);
    return peak;
}

static double hdrTargetPeakNitsForScreen(NSScreen *screen) {
    double coreDisplayPeak = coreDisplayPeakNitsForScreen(screen);
    if (coreDisplayPeak > 0.0) {
        return coreDisplayPeak;
    }
    double registryPeak = ioRegistryPeakNits();
    if (registryPeak > 0.0) {
        return registryPeak;
    }
    double edrMax = edrMaxForScreen(screen);
    if (edrMax > 1.0) {
        return fmin(fmax(edrMax * 100.0, 100.0), 10000.0);
    }
    return 100.0;
}

static double hdrMetadataMaxNits(void) {
    return 1000.0;
}

static double normalizedHdrMetadataMaxNits(double targetPeakNits) {
    if (std::isfinite(targetPeakNits) && targetPeakNits >= 100.0 && targetPeakNits <= 10000.0) {
        return targetPeakNits;
    }
    return hdrMetadataMaxNits();
}

static CGLPixelFormatObj createPlayerOpenGLPixelFormat(GLint *bufferDepth) {
    CGLPixelFormatObj pixelFormat = nullptr;
    GLint pixelCount = 0;
    CGLPixelFormatAttribute hdrAttributes[] = {
        kCGLPFAOpenGLProfile, (CGLPixelFormatAttribute)kCGLOGLPVersion_3_2_Core,
        kCGLPFAAccelerated,
        kCGLPFADoubleBuffer,
        kCGLPFAColorSize, (CGLPixelFormatAttribute)64,
        kCGLPFAColorFloat,
        kCGLPFANoRecovery,
        kCGLPFAAllowOfflineRenderers,
        (CGLPixelFormatAttribute)0
    };
    CGLError error = CGLChoosePixelFormat(hdrAttributes, &pixelFormat, &pixelCount);
    if (error == kCGLNoError && pixelFormat) {
        if (bufferDepth) {
            *bufferDepth = 16;
        }
        return pixelFormat;
    }

    CGLPixelFormatAttribute fallbackAttributes[] = {
        kCGLPFAOpenGLProfile, (CGLPixelFormatAttribute)kCGLOGLPVersion_3_2_Core,
        kCGLPFAAccelerated,
        kCGLPFADoubleBuffer,
        kCGLPFAColorSize, (CGLPixelFormatAttribute)32,
        kCGLPFANoRecovery,
        kCGLPFAAllowOfflineRenderers,
        (CGLPixelFormatAttribute)0
    };
    pixelFormat = nullptr;
    pixelCount = 0;
    error = CGLChoosePixelFormat(fallbackAttributes, &pixelFormat, &pixelCount);
    if (error == kCGLNoError && pixelFormat) {
        if (bufferDepth) {
            *bufferDepth = 8;
        }
        return pixelFormat;
    }
    return nullptr;
}

static CGLContextObj createPlayerOpenGLContext(CGLPixelFormatObj pixelFormat) {
    CGLContextObj context = nullptr;
    if (!pixelFormat || CGLCreateContext(pixelFormat, nullptr, &context) != kCGLNoError || !context) {
        return nullptr;
    }
    GLint swapInterval = 1;
    CGLSetParameter(context, kCGLCPSwapInterval, &swapInterval);
    CGLEnable(context, kCGLCEMPEngine);
    return context;
}

static void *mpvOpenGLGetProcAddress(void *ctx, const char *name) {
    if (!name) {
        return nullptr;
    }
    CFBundleRef framework = CFBundleGetBundleWithIdentifier(CFSTR("com.apple.opengl"));
    if (!framework) {
        return nullptr;
    }
    CFStringRef symbol = CFStringCreateWithCString(kCFAllocatorDefault, name, kCFStringEncodingASCII);
    if (!symbol) {
        return nullptr;
    }
    void *address = CFBundleGetFunctionPointerForName(framework, symbol);
    CFRelease(symbol);
    return address;
}

@implementation NuvioMainThreadPriorityLock {
    NSCondition *_condition;
    BOOL _mainThreadNeedsLock;
}

- (instancetype)init {
    self = [super init];
    if (!self) {
        return nil;
    }
    _condition = [NSCondition new];
    return self;
}

- (void)beforeLocking {
    [_condition lock];
    if ([NSThread isMainThread]) {
        _mainThreadNeedsLock = YES;
    } else {
        while (_mainThreadNeedsLock) {
            [_condition wait];
        }
    }
    [_condition unlock];
}

- (void)afterLocked {
    if (![NSThread isMainThread]) {
        return;
    }
    [_condition lock];
    _mainThreadNeedsLock = NO;
    [_condition broadcast];
    [_condition unlock];
}

@end

@implementation NuvioPlayerOpenGLLayer {
    __weak PlayerMetalView *_owner;
    CGLPixelFormatObj _pixelFormat;
    CGLContextObj _glContext;
    dispatch_queue_t _renderQueue;
    NSRecursiveLock *_displayLock;
    NuvioMainThreadPriorityLock *_mainThreadPriorityLock;
    NSRecursiveLock *_renderLock;
    mpv_render_context *_renderContext;
    std::atomic_bool _needsFlip;
    std::atomic_bool _forceDraw;
    std::atomic_bool _renderQueued;
}

@synthesize nuvioLiveResize = _nuvioLiveResize;
@synthesize bufferDepth = _bufferDepth;

- (instancetype)initWithOwner:(PlayerMetalView *)owner {
    self = [super init];
    if (!self) {
        return nil;
    }
    _owner = owner;
    _renderQueue = dispatch_queue_create("com.nuvio.player.mpvgl", DISPATCH_QUEUE_SERIAL);
    dispatch_set_target_queue(_renderQueue, dispatch_get_global_queue(QOS_CLASS_USER_INTERACTIVE, 0));
    _displayLock = [NSRecursiveLock new];
    _mainThreadPriorityLock = [NuvioMainThreadPriorityLock new];
    _renderLock = [NSRecursiveLock new];
    _needsFlip.store(false);
    _forceDraw.store(false);
    _renderQueued.store(false);
    _pixelFormat = createPlayerOpenGLPixelFormat(&_bufferDepth);
    _glContext = createPlayerOpenGLContext(_pixelFormat);
    self.autoresizingMask = kCALayerWidthSizable | kCALayerHeightSizable;
    self.backgroundColor = NSColor.blackColor.CGColor;
    self.opaque = YES;
    self.asynchronous = NO;
    self.needsDisplayOnBoundsChange = YES;
    if (_bufferDepth > 8) {
        self.contentsFormat = kCAContentsFormatRGBA16Float;
    }
    return self;
}

- (void)dealloc {
    if (_glContext) {
        CGLReleaseContext(_glContext);
        _glContext = nullptr;
    }
    if (_pixelFormat) {
        CGLReleasePixelFormat(_pixelFormat);
        _pixelFormat = nullptr;
    }
}

- (void)setNuvioLiveResize:(BOOL)nuvioLiveResize {
    if (_nuvioLiveResize == nuvioLiveResize) {
        return;
    }
    _nuvioLiveResize = nuvioLiveResize;
    if (nuvioLiveResize) {
        self.asynchronous = YES;
        [self requestRenderForced:YES];
    } else {
        self.asynchronous = NO;
    }
}

- (CGLPixelFormatObj)copyCGLPixelFormatForDisplayMask:(uint32_t)mask {
    return _pixelFormat ? CGLRetainPixelFormat(_pixelFormat) : nullptr;
}

- (CGLContextObj)copyCGLContextForPixelFormat:(CGLPixelFormatObj)pixelFormat {
    return _glContext ? CGLRetainContext(_glContext) : nullptr;
}

- (BOOL)canDrawInCGLContext:(CGLContextObj)ctx
                pixelFormat:(CGLPixelFormatObj)pf
               forLayerTime:(CFTimeInterval)t
                displayTime:(const CVTimeStamp *)ts {
    if (_nuvioLiveResize && [NSThread isMainThread]) {
        return NO;
    }
    if (!_nuvioLiveResize) {
        self.asynchronous = NO;
    }

    return _forceDraw.load() || _needsFlip.load();
}

- (void)drawInCGLContext:(CGLContextObj)ctx
             pixelFormat:(CGLPixelFormatObj)pf
            forLayerTime:(CFTimeInterval)t
             displayTime:(const CVTimeStamp *)ts {
    [_renderLock lock];
    mpv_render_context *renderContext = _renderContext;
    _needsFlip.store(false);
    _forceDraw.store(false);
    if (!renderContext) {
        glClearColor(0.0, 0.0, 0.0, 1.0);
        glClear(GL_COLOR_BUFFER_BIT);
        glFlush();
        [_renderLock unlock];
        return;
    }

    GLint framebuffer = 0;
    glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &framebuffer);
    CGFloat scale = self.contentsScale > 0.0 ? self.contentsScale : 1.0;
    CGSize drawableSize = CGSizeMake(
        llround(self.bounds.size.width * scale),
        llround(self.bounds.size.height * scale)
    );
    if (drawableSize.width <= 1.0 || drawableSize.height <= 1.0) {
        glClearColor(0.0, 0.0, 0.0, 1.0);
        glClear(GL_COLOR_BUFFER_BIT);
        glFlush();
        [_renderLock unlock];
        return;
    }
    glViewport(0, 0, (GLsizei)drawableSize.width, (GLsizei)drawableSize.height);
    mpv_opengl_fbo fbo = {
        (int)framebuffer,
        (int)drawableSize.width,
        (int)drawableSize.height,
        0
    };
    int flipY = 1;
    int depth = (int)_bufferDepth;
    mpv_render_param params[] = {
        { MPV_RENDER_PARAM_OPENGL_FBO, &fbo },
        { MPV_RENDER_PARAM_FLIP_Y, &flipY },
        { MPV_RENDER_PARAM_DEPTH, &depth },
        { MPV_RENDER_PARAM_INVALID, nullptr }
    };
    mpv_render_context_render(renderContext, params);
    mpv_render_context_report_swap(renderContext);
    glFlush();
    [_renderLock unlock];
}

- (void)display {
    [_mainThreadPriorityLock beforeLocking];
    [_displayLock lock];
    [_mainThreadPriorityLock afterLocked];
    if ([NSThread isMainThread]) {
        [super display];
    } else {
        [CATransaction begin];
        [super display];
        [CATransaction commit];
    }
    [CATransaction flush];
    [_displayLock unlock];
}

- (void)setMpvRenderContext:(mpv_render_context *)renderContext {
    [_renderLock lock];
    _renderContext = renderContext;
    _forceDraw.store(true);
    [_renderLock unlock];
    [self requestRenderForced:YES];
}

- (void)clearMpvRenderContext {
    [_renderLock lock];
    _renderContext = nullptr;
    _needsFlip.store(false);
    _forceDraw.store(true);
    [_renderLock unlock];
}

- (void)requestRender {
    [self requestRenderForced:NO];
}

- (void)requestRenderForced:(BOOL)force {
    if (force) {
        _forceDraw.store(true);
    }
    _needsFlip.store(true);
    bool expected = false;
    if (!_renderQueued.compare_exchange_strong(expected, true)) {
        return;
    }

    dispatch_async(_renderQueue, ^{
        self->_renderQueued.store(false);
        [self display];
    });
}

- (void)lockAndSetContext {
    if (!_glContext) {
        return;
    }
    CGLLockContext(_glContext);
    CGLSetCurrentContext(_glContext);
}

- (void)unlockContext {
    if (!_glContext) {
        return;
    }
    CGLUnlockContext(_glContext);
}

@end

static void mpvRenderUpdateCallback(void *callbackContext) {
    PlayerMetalView *view = (__bridge PlayerMetalView *)callbackContext;
    [view scheduleRenderUpdate];
}

@implementation PlayerMetalView {
    NuvioPlayerOpenGLLayer *_openGLLayer;
    mpv_render_context *_mpvRenderContext;
    BOOL _hasConfiguredEdr;
    BOOL _edrEnabled;
    BOOL _fullscreenTransitionActive;
    NSString *_edrPrimaries;
    NSString *_lastAppliedEdrLayerKey;
    double _edrMetadataMaxNits;
}

- (instancetype)initWithFrame:(NSRect)frameRect {
    self = [super initWithFrame:frameRect];
    if (!self) {
        return nil;
    }

    self.autoresizingMask = NSViewWidthSizable | NSViewHeightSizable;
    self.wantsLayer = YES;
    _openGLLayer = [[NuvioPlayerOpenGLLayer alloc] initWithOwner:self];
    _openGLLayer.frame = self.bounds;
    _openGLLayer.contentsGravity = kCAGravityResize;
    self.layer = _openGLLayer;
    [self updateMetalLayerLayout];
    return self;
}

- (BOOL)isOpaque {
    return YES;
}

- (CALayer *)makeBackingLayer {
    return _openGLLayer ?: [[NuvioPlayerOpenGLLayer alloc] initWithOwner:self];
}

- (void)layout {
    [super layout];
    [self updateMetalLayerLayout];
}

- (void)setFrameSize:(NSSize)newSize {
    [super setFrameSize:newSize];
    [self updateMetalLayerLayout];
}

- (void)setBoundsSize:(NSSize)newSize {
    [super setBoundsSize:newSize];
    [self updateMetalLayerLayout];
}

- (void)viewDidMoveToWindow {
    [super viewDidMoveToWindow];
    [self updateMetalLayerLayout];
    setBoolWithSelector(self, @"setWantsExtendedDynamicRangeContent:", YES);
    setBoolWithSelector(self.window, @"setWantsExtendedDynamicRangeContent:", YES);
    setBoolWithSelector(self.window.contentView, @"setWantsExtendedDynamicRangeContent:", YES);
    setBoolWithSelector(_openGLLayer, @"setWantsExtendedDynamicRangeContent:", YES);
}

- (void)viewWillStartLiveResize {
    [super viewWillStartLiveResize];
    _openGLLayer.nuvioLiveResize = YES;
}

- (void)viewDidEndLiveResize {
    [super viewDidEndLiveResize];
    // The bridge clears resize mode on its settle timer, after AppKit has
    // finished the release/fullscreen layout burst.
}

- (void)setFullscreenTransitionActive:(BOOL)active {
    _fullscreenTransitionActive = active;
    BOOL transitionLike = active || self.inLiveResize || self.window.inLiveResize;
    _openGLLayer.nuvioLiveResize = transitionLike;
    if (!transitionLike) {
        [self updateMetalLayerLayout];
        [_openGLLayer requestRenderForced:YES];
    }
}

- (void)updateMetalLayerLayout {
    if (!_openGLLayer) {
        return;
    }

    NSSize boundsSize = self.bounds.size;
    if (boundsSize.width <= 1.0 || boundsSize.height <= 1.0) {
        return;
    }

    CGFloat scale = self.window.backingScaleFactor > 0.0
        ? self.window.backingScaleFactor
        : NSScreen.mainScreen.backingScaleFactor;
    BOOL liveResize = self.inLiveResize || self.window.inLiveResize || _fullscreenTransitionActive;
    [CATransaction begin];
    [CATransaction setDisableActions:YES];
    _openGLLayer.nuvioLiveResize = liveResize;
    _openGLLayer.contentsScale = scale;
    _openGLLayer.frame = self.bounds;
    if (!liveResize) {
        [self refreshMetalLayerEdrState];
        [_openGLLayer requestRenderForced:NO];
    }
    [CATransaction commit];
}

- (void)refreshMetalLayerEdrState {
    if (!_hasConfiguredEdr || !_openGLLayer) {
        return;
    }
    NSString *stateKey = [NSString stringWithFormat:
        @"%@:%@:%0.0f",
        _edrEnabled ? @"hdr" : @"sdr",
        _edrPrimaries ?: @"auto",
        normalizedHdrMetadataMaxNits(_edrMetadataMaxNits)
    ];
    if (_lastAppliedEdrLayerKey && [_lastAppliedEdrLayerKey isEqualToString:stateKey]) {
        return;
    }

    setBoolWithSelector(self, @"setWantsExtendedDynamicRangeContent:", YES);
    setBoolWithSelector(self.window, @"setWantsExtendedDynamicRangeContent:", YES);
    setBoolWithSelector(self.window.contentView, @"setWantsExtendedDynamicRangeContent:", YES);
    setBoolWithSelector(_openGLLayer, @"setWantsExtendedDynamicRangeContent:", YES);

    CGColorSpaceRef colorSpace = _edrEnabled
        ? copyPqColorSpaceForPrimaries(_edrPrimaries)
        : CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
    if (colorSpace) {
        setLayerColorSpace(_openGLLayer, colorSpace);
        CGColorSpaceRelease(colorSpace);
    }

    if (_edrEnabled) {
        setLayerEdrMetadata(_openGLLayer, 0.0, normalizedHdrMetadataMaxNits(_edrMetadataMaxNits), 1.0);
    } else {
        clearLayerEdrMetadata(_openGLLayer);
    }
    _lastAppliedEdrLayerKey = [stateKey copy];
    [_openGLLayer requestRender];
}

- (void)configureExtendedDynamicRange:(BOOL)enabled primaries:(NSString *)primaries targetPeakNits:(double)targetPeakNits {
    _hasConfiguredEdr = YES;
    _edrEnabled = enabled;
    _edrPrimaries = [primaries copy];
    _edrMetadataMaxNits = enabled ? normalizedHdrMetadataMaxNits(targetPeakNits) : hdrMetadataMaxNits();
    _lastAppliedEdrLayerKey = nil;

    setBoolWithSelector(self, @"setWantsExtendedDynamicRangeContent:", YES);
    setBoolWithSelector(self.window, @"setWantsExtendedDynamicRangeContent:", YES);
    setBoolWithSelector(self.window.contentView, @"setWantsExtendedDynamicRangeContent:", YES);
    setBoolWithSelector(_openGLLayer, @"setWantsExtendedDynamicRangeContent:", YES);

    CGColorSpaceRef colorSpace = enabled
        ? copyPqColorSpaceForPrimaries(primaries)
        : CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
    if (colorSpace) {
        setLayerColorSpace(_openGLLayer, colorSpace);
    }
    if (colorSpace) {
        CGColorSpaceRelease(colorSpace);
    }

    if (enabled) {
        setLayerEdrMetadata(_openGLLayer, 0.0, _edrMetadataMaxNits, 1.0);
    } else {
        clearLayerEdrMetadata(_openGLLayer);
    }
    _lastAppliedEdrLayerKey = [[NSString stringWithFormat:
        @"%@:%@:%0.0f",
        enabled ? @"hdr" : @"sdr",
        primaries ?: @"auto",
        _edrMetadataMaxNits
    ] copy];
    [_openGLLayer requestRender];
}

- (BOOL)createMpvRenderContext:(mpv_handle *)mpv error:(NSString **)error {
    if (_mpvRenderContext) {
        return YES;
    }
    if (!_openGLLayer) {
        if (error) {
            *error = @"OpenGL layer unavailable";
        }
        return NO;
    }

    [_openGLLayer lockAndSetContext];
    const char *apiType = MPV_RENDER_API_TYPE_OPENGL;
    mpv_opengl_init_params initParams = {
        mpvOpenGLGetProcAddress,
        nullptr
    };
    mpv_render_param params[] = {
        { MPV_RENDER_PARAM_API_TYPE, (void *)apiType },
        { MPV_RENDER_PARAM_OPENGL_INIT_PARAMS, &initParams },
        { MPV_RENDER_PARAM_INVALID, nullptr }
    };
    int result = mpv_render_context_create(&_mpvRenderContext, mpv, params);
    [_openGLLayer unlockContext];
    if (result < 0) {
        if (error) {
            *error = [NSString stringWithFormat:@"mpv_render_context_create failed: %s", mpv_error_string(result)];
        }
        return NO;
    }

    [_openGLLayer setMpvRenderContext:_mpvRenderContext];
    mpv_render_context_set_update_callback(
        _mpvRenderContext,
        mpvRenderUpdateCallback,
        (__bridge void *)self
    );
    return YES;
}

- (void)destroyMpvRenderContext {
    if (!_mpvRenderContext) {
        return;
    }
    mpv_render_context *renderContext = _mpvRenderContext;
    _mpvRenderContext = nullptr;
    mpv_render_context_set_update_callback(renderContext, nullptr, nullptr);
    [_openGLLayer clearMpvRenderContext];
    [_openGLLayer lockAndSetContext];
    mpv_render_context_free(renderContext);
    [_openGLLayer unlockContext];
}

- (void)scheduleRenderUpdate {
    [_openGLLayer requestRender];
}

- (double)edrMax {
    return edrMaxForScreen(self.window.screen ?: NSScreen.mainScreen);
}

- (double)hdrTargetPeakNits {
    return hdrTargetPeakNitsForScreen(self.window.screen ?: NSScreen.mainScreen);
}

- (CGSize)drawableSize {
    if (!_openGLLayer) {
        return CGSizeZero;
    }
    CGFloat scale = _openGLLayer.contentsScale > 0.0 ? _openGLLayer.contentsScale : 1.0;
    return CGSizeMake(
        llround(_openGLLayer.bounds.size.width * scale),
        llround(_openGLLayer.bounds.size.height * scale)
    );
}

@end

@implementation PlayerScriptHandler
- (void)userContentController:(WKUserContentController *)userContentController
      didReceiveScriptMessage:(WKScriptMessage *)message {
    if ([message.body isKindOfClass:[NSDictionary class]]) {
        [self.player handleScriptMessage:(NSDictionary *)message.body];
    }
}
@end

static NSString *javaScriptStringLiteral(NSString *value) {
    NSArray *array = @[value ?: @""];
    NSError *error = nil;
    NSData *data = [NSJSONSerialization dataWithJSONObject:array options:0 error:&error];
    if (!data) {
        return @"\"\"";
    }
    NSString *jsonArray = [[NSString alloc] initWithData:data encoding:NSUTF8StringEncoding];
    if (jsonArray.length < 2) {
        return @"\"\"";
    }
    return [jsonArray substringWithRange:NSMakeRange(1, jsonArray.length - 2)];
}

static void setMpvOptionString(mpv_handle *mpv, const char *name, const char *value) {
    mpv_set_option_string(mpv, name, value);
}

// ---- Seek-bar preview thumbnailer ---------------------------------------
// A separate, headless libmpv instance renders one frame at a requested
// timestamp through the software render API. The main playback player is never
// seeked or paused for previews.

struct SeekThumbnailer {
    mpv_handle *mpv = nullptr;
    mpv_render_context *renderContext = nullptr;
    std::atomic<int> frameSequence{0};
    std::vector<unsigned char> pixels;
    bool loaded = false;
};

static void seekThumbnailerUpdateCallback(void *context) {
    static_cast<SeekThumbnailer *>(context)->frameSequence.fetch_add(1, std::memory_order_relaxed);
}

static double seekThumbnailerNowMs() {
    return std::chrono::duration<double, std::milli>(
        std::chrono::steady_clock::now().time_since_epoch()
    ).count();
}

static void seekThumbnailerDispose(SeekThumbnailer *thumbnailer) {
    if (!thumbnailer) return;
    if (thumbnailer->renderContext) {
        mpv_render_context_free(thumbnailer->renderContext);
        thumbnailer->renderContext = nullptr;
    }
    if (thumbnailer->mpv) {
        mpv_terminate_destroy(thumbnailer->mpv);
        thumbnailer->mpv = nullptr;
    }
    delete thumbnailer;
}

static SeekThumbnailer *seekThumbnailerCreate(
    const std::string &sourceUrl,
    const std::vector<std::string> &headerLines,
    const std::string &lavfOptions
) {
    setlocale(LC_NUMERIC, "C");
    auto *thumbnailer = new SeekThumbnailer();
    thumbnailer->mpv = mpv_create();
    if (!thumbnailer->mpv) {
        delete thumbnailer;
        return nullptr;
    }
    mpv_handle *mpv = thumbnailer->mpv;
    setMpvOptionString(mpv, "config", "no");
    setMpvOptionString(mpv, "osc", "no");
    setMpvOptionString(mpv, "load-scripts", "no");
    setMpvOptionString(mpv, "input-default-bindings", "no");
    setMpvOptionString(mpv, "input-vo-keyboard", "no");
    setMpvOptionString(mpv, "terminal", "no");
    setMpvOptionString(mpv, "msg-level", "all=no");
    setMpvOptionString(mpv, "vo", "libmpv");
    setMpvOptionString(mpv, "ao", "null");
    setMpvOptionString(mpv, "audio", "no");
    setMpvOptionString(mpv, "sub", "no");
    setMpvOptionString(mpv, "osd-level", "0");
    setMpvOptionString(mpv, "pause", "yes");
    setMpvOptionString(mpv, "keep-open", "always");
    setMpvOptionString(mpv, "hr-seek", "yes");
    setMpvOptionString(mpv, "idle", "yes");
    setMpvOptionString(mpv, "hwdec", "no");
    setMpvOptionString(mpv, "vd-lavc-threads", "2");
    setMpvOptionString(mpv, "vd-lavc-skiploopfilter", "all");
    setMpvOptionString(mpv, "vd-lavc-software-fallback", "yes");
    setMpvOptionString(mpv, "demuxer-readahead-secs", "0");
    setMpvOptionString(mpv, "demuxer-max-bytes", "8MiB");
    setMpvOptionString(mpv, "demuxer-max-back-bytes", "4MiB");
    setMpvOptionString(mpv, "autocreate-playlist", "no");
    setMpvOptionString(mpv, "autoload-files", "no");
    setMpvOptionString(mpv, "ytdl", "no");
    setMpvOptionString(mpv, "video-timing-offset", "0");
    setMpvOptionString(
        mpv,
        "stream-lavf-o",
        "reconnect=1,reconnect_on_network_error=1,reconnect_on_http_error=%23%408,429,500,502,503,504,reconnect_delay_max=15"
    );
    if (!headerLines.empty()) {
        std::string headers;
        for (size_t index = 0; index < headerLines.size(); index++) {
            if (index > 0) headers.push_back(',');
            for (char c : headerLines[index]) {
                if (c == '\\' || c == ',') headers.push_back('\\');
                headers.push_back(c);
            }
        }
        setMpvOptionString(mpv, "http-header-fields", headers.c_str());
    }
    if (!lavfOptions.empty()) {
        setMpvOptionString(mpv, "demuxer-lavf-o", lavfOptions.c_str());
    }
    if (mpv_initialize(mpv) < 0) {
        mpv_terminate_destroy(mpv);
        delete thumbnailer;
        return nullptr;
    }
    mpv_render_param createParams[] = {
        {MPV_RENDER_PARAM_API_TYPE, (void *)MPV_RENDER_API_TYPE_SW},
        {MPV_RENDER_PARAM_INVALID, nullptr},
    };
    if (mpv_render_context_create(&thumbnailer->renderContext, mpv, createParams) < 0) {
        mpv_terminate_destroy(mpv);
        delete thumbnailer;
        return nullptr;
    }
    mpv_render_context_set_update_callback(
        thumbnailer->renderContext,
        seekThumbnailerUpdateCallback,
        thumbnailer
    );
    const char *loadCommand[] = {"loadfile", sourceUrl.c_str(), "replace", nullptr};
    if (mpv_command(mpv, loadCommand) < 0) {
        seekThumbnailerDispose(thumbnailer);
        return nullptr;
    }
    return thumbnailer;
}

static bool seekThumbnailerGrab(
    SeekThumbnailer *thumbnailer,
    long long positionMs,
    int width,
    int height,
    bool exact
) {
    if (!thumbnailer || !thumbnailer->mpv || !thumbnailer->renderContext) return false;
    if (width <= 0 || height <= 0 || width > 1024 || height > 1024) return false;
    mpv_handle *mpv = thumbnailer->mpv;
    if (!thumbnailer->loaded) {
        double deadline = seekThumbnailerNowMs() + 15000.0;
        while (seekThumbnailerNowMs() < deadline) {
            mpv_event *event = mpv_wait_event(mpv, 0.02);
            if (event->event_id == MPV_EVENT_FILE_LOADED) {
                thumbnailer->loaded = true;
                break;
            }
            if (event->event_id == MPV_EVENT_END_FILE || event->event_id == MPV_EVENT_SHUTDOWN) {
                return false;
            }
        }
        if (!thumbnailer->loaded) return false;
    }
    // Drop any events queued since the previous grab so an old restart cannot be mistaken for this seek's.
    while (true) {
        mpv_event *event = mpv_wait_event(mpv, 0.0);
        if (event->event_id == MPV_EVENT_NONE) break;
    }
    char position[32];
    double seconds = positionMs > 0 ? (double)positionMs / 1000.0 : 0.0;
    snprintf(position, sizeof(position), "%.3f", seconds);
    // Fast hovers seek to the nearest keyframe (much quicker on remote/P2P streams); once the
    // pointer rests, the worker asks for an exact seek to refine the frame.
    const char *seekCommand[] = {"seek", position, exact ? "absolute+exact" : "absolute+keyframes", nullptr};
    if (mpv_command(mpv, seekCommand) < 0) return false;

    bool restartSeen = false;
    int sequenceAtRestart = 0;
    int renderedWidth = 0;
    int renderedHeight = 0;
    double now = seekThumbnailerNowMs();
    double deadline = now + 10000.0;
    double restartFallbackAt = 0.0;
    while (seekThumbnailerNowMs() < deadline) {
        mpv_event *event = mpv_wait_event(mpv, 0.005);
        if (event->event_id == MPV_EVENT_END_FILE || event->event_id == MPV_EVENT_SHUTDOWN) {
            return false;
        }
        if (event->event_id == MPV_EVENT_PLAYBACK_RESTART && !restartSeen) {
            restartSeen = true;
            sequenceAtRestart = thumbnailer->frameSequence.load(std::memory_order_relaxed);
            restartFallbackAt = seekThumbnailerNowMs() + 150.0;
        }
        if (!restartSeen) continue;
        bool frameCallbackSeen = thumbnailer->frameSequence.load(std::memory_order_relaxed) > sequenceAtRestart;
        bool renderFrame = false;
        if (frameCallbackSeen) {
            uint64_t flags = mpv_render_context_update(thumbnailer->renderContext);
            renderFrame = (flags & MPV_RENDER_UPDATE_FRAME) != 0;
        } else if (seekThumbnailerNowMs() >= restartFallbackAt) {
            // Some seeks complete with the target frame already queued and no further update
            // callback; render the current frame once the short callback grace period expires.
            mpv_render_context_update(thumbnailer->renderContext);
            renderFrame = true;
        }
        if (!renderFrame) continue;
        size_t needed = (size_t)width * (size_t)height * 4;
        if (thumbnailer->pixels.size() != needed) {
            thumbnailer->pixels.assign(needed, 0);
        }
        size_t stride = (size_t)width * 4;
        int renderSize[2] = {width, height};
        char format[] = "bgra";
        mpv_render_param renderParams[] = {
            {MPV_RENDER_PARAM_SW_SIZE, renderSize},
            {MPV_RENDER_PARAM_SW_FORMAT, format},
            {MPV_RENDER_PARAM_SW_STRIDE, &stride},
            {MPV_RENDER_PARAM_SW_POINTER, thumbnailer->pixels.data()},
            {MPV_RENDER_PARAM_INVALID, nullptr},
        };
        if (mpv_render_context_render(thumbnailer->renderContext, renderParams) < 0) {
            return false;
        }
        renderedWidth = width;
        renderedHeight = height;
        break;
    }
    return renderedWidth == width && renderedHeight == height;
}

@implementation MpvWebPlayer {
    NSView *_hostView;
    PlayerMetalView *_videoView;
    WKWebView *_webView;
    PlayerScriptHandler *_scriptHandler;
    mpv_handle *_mpv;
    NSTimer *_timer;
    NSTimer *_resizeSettleTimer;
    NSTimer *_fullscreenTransitionTimer;
    NSTimer *_controlsResizeEndTimer;
    id _playerKeyMonitor;
    id _windowTrackingMonitor;
    __weak NSWindow *_windowTrackingWindow;
    NSInteger _windowTrackingEdge;
    NSPoint _windowTrackingStartMouse;
    NSRect _windowTrackingStartFrame;
    BOOL _remoteCommandsActive;
    BOOL _audioErrorSeen;
    NSString *_lastNowPlayingTitle;
    BOOL _lastNowPlayingPaused;
    double _lastNowPlayingDuration;
    double _lastNowPlayingPosition;
    double _lastNowPlayingSpeed;
    NSTimeInterval _lastNowPlayingPushedAt;
    NSString *_nowPlayingArtworkUrl;
    MPMediaItemArtwork *_nowPlayingArtwork;
    NSURLSessionDataTask *_nowPlayingArtworkTask;
    NSString *_nowPlayingTitleOverride;
    NSString *_nowPlayingSubtitle;
    BOOL _nowPlayingMetadataDirty;
    JavaVM *_javaVm;
    jobject _eventSink;
    jmethodID _eventMethod;
    jmethodID _logMethod;
    NSString *_lastConfiguredHdrKey;
    NSString *_lastResizeRefreshKey;
    dispatch_queue_t _mpvEventQueue;
    // Drains mpv's event queue (property observations, async replies, log lines).
    dispatch_queue_t _mpvDrainQueue;
    std::atomic_bool _mpvDrainStopped;
    // True once mpv reports current-ao == avfoundation. That AO buffers deeply
    // inside AVSampleBufferAudioRenderer, so softvol changes lag; its own
    // renderer volume (ao-volume) applies instantly.
    std::atomic_bool _aoIsAvfoundation;
    std::atomic<double> _requestedVolumePercent;
    BOOL _didFocusControlsWebView;
    BOOL _controlsWebReady;
    BOOL _fullscreenTransitionActive;
    NSString *_pendingControlsJson;
    double _initialStartSeconds;
    BOOL _controlsSyncInFlight;
    NSRect _lastAppliedNativeLayoutBounds;
    BOOL _lastAppliedNativeLayoutWasLiveResize;
    NSTimeInterval _lightweightResizeSettleUntil;
    NSSize _lastControlsViewportNudgeSize;
    NSTimeInterval _lastControlsViewportNudgeAt;
    std::atomic<double> _cachedDurationSeconds;
    std::atomic<double> _cachedPositionSeconds;
    std::mutex _cachedPositionLock;
    double _cachedPositionStamp;
    uint64_t _cachedPositionGeneration;
    std::atomic<double> _cachedCacheAheadSeconds;
    std::atomic<double> _cachedSpeed;
    std::atomic_bool _cachedPaused;
    std::atomic_bool _cachedLoading;
    std::atomic_bool _cachedEnded;
    std::mutex _subtitleStyleMutex;
    BOOL _hasAppliedSubtitleStyle;
    BOOL _appliedSubtitleUseLibass;
    NSString *_appliedSubtitleTextColor;
    NSString *_appliedSubtitleBackgroundColor;
    NSString *_appliedSubtitleOutlineColor;
    double _appliedSubtitleOutlineSize;
    BOOL _appliedSubtitleBold;
    double _appliedSubtitleFontSize;
    int64_t _appliedSubtitleRawPosition;
    int64_t _appliedSubtitlePosition;
    double _appliedSubtitleScale;
    NSString *_appliedSubtitleAssOverride;
    NSString *_appliedSubtitleAssStyleOverride;
    BOOL _appliedSubtitleStripSdh;
}

- (instancetype)initWithHostView:(NSView *)hostView
                       sourceUrl:(NSString *)sourceUrl
                    headerLines:(NSArray<NSString *> *)headerLines
                     lavfOptions:(NSString *)lavfOptions
                   playWhenReady:(BOOL)playWhenReady
                initialPositionMs:(long long)initialPositionMs
          initialProgressFraction:(float)initialProgressFraction
                      controlsUrl:(NSString *)controlsUrl
                   decoderPriority:(int)decoderPriority
                           javaVm:(JavaVM *)javaVm
                        eventSink:(jobject)eventSink
                      eventMethod:(jmethodID)eventMethod
                        logMethod:(jmethodID)logMethod {
    self = [super init];
    if (!self) {
        return nil;
    }

    _cachedDurationSeconds.store(0.0);
    _cachedPositionSeconds.store(initialPositionMs > 0 ? (double)initialPositionMs / 1000.0 : 0.0);
    _cachedPositionStamp = CACurrentMediaTime();
    _cachedCacheAheadSeconds.store(0.0);
    _cachedSpeed.store(1.0);
    _cachedPaused.store(!playWhenReady);
    _cachedLoading.store(true);
    _cachedEnded.store(false);
    _mpvEventQueue = dispatch_queue_create("com.nuvio.desktop.mpv-events", DISPATCH_QUEUE_SERIAL);
    _mpvDrainQueue = dispatch_queue_create("com.nuvio.desktop.mpv-drain", DISPATCH_QUEUE_SERIAL);
    _mpvDrainStopped.store(false);
    _aoIsAvfoundation.store(false);
    _requestedVolumePercent.store(100.0);
    _javaVm = javaVm;
    _eventSink = eventSink;
    _eventMethod = eventMethod;
    _logMethod = logMethod;

    _hostView = hostView;
    _hostView.wantsLayer = YES;
    _hostView.layer.backgroundColor = NSColor.blackColor.CGColor;
    [_hostView setPostsFrameChangedNotifications:YES];
    [_hostView setPostsBoundsChangedNotifications:YES];

    _videoView = [[PlayerMetalView alloc] initWithFrame:_hostView.bounds];
    [_hostView addSubview:_videoView];

    _scriptHandler = [PlayerScriptHandler new];
    _scriptHandler.player = self;
    WKUserContentController *contentController = [WKUserContentController new];
    [contentController addScriptMessageHandler:_scriptHandler name:@"player"];

    WKWebViewConfiguration *configuration = [WKWebViewConfiguration new];
    configuration.userContentController = contentController;
    _webView = [[PlayerControlsWebView alloc] initWithFrame:_hostView.bounds configuration:configuration];
    _webView.autoresizingMask = NSViewWidthSizable | NSViewHeightSizable;
    _webView.wantsLayer = YES;
    [_webView setValue:@NO forKey:@"drawsBackground"];
    [_hostView addSubview:_webView positioned:NSWindowAbove relativeTo:_videoView];
    NSURL *controlsURL = [NSURL URLWithString:controlsUrl ?: @""];
    if (!controlsURL) {
        @throw [NSException exceptionWithName:@"PlayerBridgeError"
                                       reason:@"Invalid native player controls URL."
                                     userInfo:nil];
    }
    if (controlsURL.isFileURL) {
        [_webView loadFileURL:controlsURL allowingReadAccessToURL:[controlsURL URLByDeletingLastPathComponent]];
    } else {
        [_webView loadRequest:[NSURLRequest requestWithURL:controlsURL]];
    }
    [[NSNotificationCenter defaultCenter] addObserver:self
                                             selector:@selector(hostViewFrameDidChange:)
                                                 name:NSViewFrameDidChangeNotification
                                               object:_hostView];
    [[NSNotificationCenter defaultCenter] addObserver:self
                                             selector:@selector(hostViewBoundsDidChange:)
                                                 name:NSViewBoundsDidChangeNotification
                                               object:_hostView];
    [[NSNotificationCenter defaultCenter] addObserver:self
                                             selector:@selector(windowWillEnterFullScreen:)
                                                 name:NSWindowWillEnterFullScreenNotification
                                               object:nil];
    [[NSNotificationCenter defaultCenter] addObserver:self
                                             selector:@selector(windowDidEnterFullScreen:)
                                                 name:NSWindowDidEnterFullScreenNotification
                                               object:nil];
    [[NSNotificationCenter defaultCenter] addObserver:self
                                             selector:@selector(windowWillExitFullScreen:)
                                                 name:NSWindowWillExitFullScreenNotification
                                               object:nil];
    [[NSNotificationCenter defaultCenter] addObserver:self
                                             selector:@selector(windowDidExitFullScreen:)
                                                 name:NSWindowDidExitFullScreenNotification
                                               object:nil];
    __weak MpvWebPlayer *weakSelf = self;
    NSEventMask playerKeys = NSEventMaskSystemDefined | NSEventMaskKeyDown;
    _playerKeyMonitor = [NSEvent addLocalMonitorForEventsMatchingMask:playerKeys
                                                              handler:^NSEvent *(NSEvent *event) {
        MpvWebPlayer *strongSelf = weakSelf;
        if (!strongSelf) {
            return event;
        }
        return [strongSelf handlePlayerKeyEvent:event];
    }];
    [self activateRemoteCommands];
    [self layoutNativeSubviews];
    dispatch_async(dispatch_get_main_queue(), ^{
        [self focusControlsWebViewIfNeeded];
    });

    [self startMpvWithSource:sourceUrl
                 headerLines:headerLines
                 lavfOptions:lavfOptions
                playWhenReady:playWhenReady
             initialPositionMs:initialPositionMs
       initialProgressFraction:initialProgressFraction
              decoderPriority:decoderPriority];
    _timer = [NSTimer scheduledTimerWithTimeInterval:0.5
                                             target:self
                                           selector:@selector(syncControls)
                                           userInfo:nil
                                            repeats:YES];
    return self;
}

- (void)focusControlsWebViewIfNeeded {
    if (_didFocusControlsWebView || !_webView || !_webView.window) {
        return;
    }
    [self requestFocus];
}

- (void)requestFocus {
    if (!_webView || !_webView.window) {
        return;
    }
    _didFocusControlsWebView = YES;
    [_webView.window makeFirstResponder:_webView];
}

- (void)beginWindowDrag {
    // AppKit requires the original mouse event for performWindowDragWithEvent:;
    // the native view remains movable through the window manager on macOS.
}

- (void)reparentSurfaceToHostView:(NSView *)newHostView {
    if (!newHostView || !newHostView.window) return;
    [self endWindowTracking];
    NSView *oldHostView = _hostView;
    [[NSNotificationCenter defaultCenter] removeObserver:self
                                                      name:NSViewFrameDidChangeNotification
                                                    object:oldHostView];
    [[NSNotificationCenter defaultCenter] removeObserver:self
                                                      name:NSViewBoundsDidChangeNotification
                                                    object:oldHostView];
    [_videoView removeFromSuperview];
    [_webView removeFromSuperview];
    _hostView = newHostView;
    _hostView.wantsLayer = YES;
    _hostView.layer.backgroundColor = NSColor.blackColor.CGColor;
    [_hostView setPostsFrameChangedNotifications:YES];
    [_hostView setPostsBoundsChangedNotifications:YES];
    [_hostView addSubview:_videoView];
    [_hostView addSubview:_webView positioned:NSWindowAbove relativeTo:_videoView];
    [[NSNotificationCenter defaultCenter] addObserver:self
                                             selector:@selector(hostViewFrameDidChange:)
                                                 name:NSViewFrameDidChangeNotification
                                               object:_hostView];
    [[NSNotificationCenter defaultCenter] addObserver:self
                                             selector:@selector(hostViewBoundsDidChange:)
                                                 name:NSViewBoundsDidChangeNotification
                                               object:_hostView];
    _didFocusControlsWebView = NO;
    // A reparent is a discrete move, not an animated resize. Without this reset the
    // size difference reads as a layout jump and holds the layer in resize mode for
    // the 1.25 s transition plus settle delay; while paused, nothing draws until then.
    _lastAppliedNativeLayoutBounds = NSZeroRect;
    _lastAppliedNativeLayoutWasLiveResize = NO;
    _lightweightResizeSettleUntil = 0.0;
    if (!_fullscreenTransitionActive) {
        [_videoView setFullscreenTransitionActive:NO];
    }
    [self layoutNativeSubviews];
    [_videoView updateMetalLayerLayout];
    [_videoView scheduleRenderUpdate];
    [self requestFocus];
}

- (void)layoutControlsWebViewToBounds:(NSRect)bounds immediate:(BOOL)immediate {
    if (!_webView) {
        return;
    }

    if (!NSEqualRects(_webView.frame, bounds)) {
        _webView.frame = bounds;
    }
    if (!immediate) {
        return;
    }

    [_webView setNeedsLayout:YES];
    [_webView layoutSubtreeIfNeeded];
    [_webView setNeedsDisplay:YES];

    NSTimeInterval now = NSDate.timeIntervalSinceReferenceDate;
    BOOL sizeChanged = !NSEqualSizes(_lastControlsViewportNudgeSize, bounds.size);
    if (!_controlsWebReady || !sizeChanged || now - _lastControlsViewportNudgeAt < 0.05) {
        return;
    }

    _lastControlsViewportNudgeSize = bounds.size;
    _lastControlsViewportNudgeAt = now;
    NSString *script = @"window.nuvioNativeViewportChanged ? window.nuvioNativeViewportChanged() : window.dispatchEvent(new Event('resize'));";
    [_webView evaluateJavaScript:script completionHandler:nil];
    [self scheduleControlsResizeEnded];
}

// The controls page hides PiP chrome between viewport-changed and resize-ended.
// Windows reports the end of its modal size loop; AppKit has no equivalent for
// programmatic and reparent-driven size changes, so close the pair once layout is quiet.
- (void)scheduleControlsResizeEnded {
    [_controlsResizeEndTimer invalidate];
    _controlsResizeEndTimer = [NSTimer scheduledTimerWithTimeInterval:0.25
                                                               target:self
                                                             selector:@selector(handleControlsResizeEndTimer:)
                                                             userInfo:nil
                                                              repeats:NO];
}

- (void)handleControlsResizeEndTimer:(NSTimer *)timer {
    _controlsResizeEndTimer = nil;
    if (!_webView) {
        return;
    }
    if (_windowTrackingMonitor && ([NSEvent pressedMouseButtons] & 1) == 0) {
        // Deactivation can swallow the mouse-up the monitor waits for.
        [self endWindowTracking];
    }
    if (_windowTrackingMonitor || [self isNativeLiveResize] || _fullscreenTransitionActive) {
        [self scheduleControlsResizeEnded];
        return;
    }
    NSString *script = @"window.nuvioNativeResizeEnded ? window.nuvioNativeResizeEnded() : document.getElementById('playerRoot')?.classList.remove('native-resizing');";
    [_webView evaluateJavaScript:script completionHandler:nil];
}

// The PiP window is a borderless AWT window, which AppKit neither moves nor resizes.
// The controls page detects the gesture and asks for it here while the button is
// still down; follow the mouse with a monitor so WebKit still sees the mouse-up.
- (void)beginWindowTrackingWithEdge:(NSInteger)edge {
    NSWindow *window = _hostView.window;
    if (!window || ([NSEvent pressedMouseButtons] & 1) == 0) {
        if (edge != 0) {
            [self scheduleControlsResizeEnded];
        }
        return;
    }
    [self endWindowTracking];
    _windowTrackingWindow = window;
    _windowTrackingEdge = edge;
    _windowTrackingStartMouse = [NSEvent mouseLocation];
    _windowTrackingStartFrame = window.frame;
    __weak MpvWebPlayer *weakSelf = self;
    __weak NSWindow *weakWindow = window;
    _windowTrackingMonitor = [NSEvent addLocalMonitorForEventsMatchingMask:NSEventMaskLeftMouseDragged | NSEventMaskLeftMouseUp
                                                                   handler:^NSEvent *(NSEvent *event) {
        MpvWebPlayer *player = weakSelf;
        if (!player) {
            return event;
        }
        if (event.window != weakWindow || event.type == NSEventTypeLeftMouseUp) {
            [player endWindowTracking];
        } else {
            [player trackWindowToMouse:[NSEvent mouseLocation]];
        }
        return event;
    }];
    if (edge != 0) {
        // Arm the lost-mouse-up check now; live layout does not schedule it.
        [self scheduleControlsResizeEnded];
    }
}

- (void)trackWindowToMouse:(NSPoint)mouse {
    NSWindow *window = _windowTrackingWindow;
    // Leaving PiP mid-gesture reparents the player; never apply PiP geometry elsewhere.
    if (!window || window != _hostView.window) {
        [self endWindowTracking];
        return;
    }
    CGFloat dx = mouse.x - _windowTrackingStartMouse.x;
    CGFloat dy = mouse.y - _windowTrackingStartMouse.y;
    NSRect start = _windowTrackingStartFrame;
    if (_windowTrackingEdge == 0) {
        [window setFrameOrigin:NSMakePoint(start.origin.x + dx, start.origin.y + dy)];
        return;
    }

    // Edge codes match Win32 hit tests: 10 left, 11 right, 12 top, 13 top-left,
    // 14 top-right, 15 bottom, 16 bottom-left, 17 bottom-right.
    NSInteger edge = _windowTrackingEdge;
    BOOL left = edge == 10 || edge == 13 || edge == 16;
    BOOL right = edge == 11 || edge == 14 || edge == 17;
    BOOL top = edge == 12 || edge == 13 || edge == 14;
    BOOL bottom = edge == 15 || edge == 16 || edge == 17;

    NSSize aspect = window.contentAspectRatio;
    float ratio = aspect.width > 0.0 && aspect.height > 0.0
        ? (float)(aspect.width / aspect.height)
        : (float)(start.size.width / MAX(start.size.height, 1.0));
    CGFloat widthDelta = left ? -dx : (right ? dx : 0.0);
    CGFloat heightDelta = top ? dy : (bottom ? -dy : 0.0);
    CGFloat width;
    if ((left || right) && (top || bottom)) {
        // Project the drag onto the aspect diagonal. Picking whichever axis moved
        // further flips between two sizes on diagonal drags, which reads as jitter.
        // Project the displacement, not the start size, whose height was truncated.
        CGFloat r = (CGFloat)ratio;
        width = start.size.width + (widthDelta * r * r + heightDelta * r) / (r * r + 1.0);
    } else if (left || right) {
        width = start.size.width + widthDelta;
    } else {
        width = (start.size.height + heightDelta) * ratio;
    }

    // Keep the edges opposite the drag fixed and stop the moving edges at the visible frame.
    NSRect visible = (window.screen ?: NSScreen.mainScreen).visibleFrame;
    if (visible.size.width > 0.0 && visible.size.height > 0.0) {
        CGFloat widthLimit = left ? NSMaxX(start) - NSMinX(visible) : NSMaxX(visible) - NSMinX(start);
        CGFloat heightLimit = top ? NSMaxY(visible) - NSMinY(start) : NSMaxY(start) - NSMinY(visible);
        CGFloat maxWidth = MIN(widthLimit, heightLimit * ratio);
        width = MIN(width, MAX(maxWidth, start.size.width));
    }
    NSSize minSize = window.minSize;
    width = floor(MAX(width, MAX(minSize.width, minSize.height * ratio)));
    // Match the PiP window's default bounds, (width / aspectRatio).toInt() in float.
    CGFloat height = MAX((CGFloat)(int)((float)width / ratio), minSize.height);

    CGFloat x = left ? NSMaxX(start) - width : NSMinX(start);
    CGFloat y = top ? NSMinY(start) : NSMaxY(start) - height;
    [window setFrame:NSMakeRect(x, y, width, height) display:YES];
}

- (void)endWindowTracking {
    if (!_windowTrackingMonitor) {
        return;
    }
    [NSEvent removeMonitor:_windowTrackingMonitor];
    _windowTrackingMonitor = nil;
    _windowTrackingWindow = nil;
    if (_windowTrackingEdge != 0) {
        _windowTrackingEdge = 0;
        // Leave resize mode through the same settle path as an AppKit live resize.
        [self layoutNativeSubviews];
        [self scheduleControlsResizeEnded];
    }
}

// AppKit only reports live resize for its own resize loop. Treat the PiP resize
// tracked above the same way so each step skips the full WebKit and synchronous
// GL layout, which cannot keep up with mouse-drag frame changes.
- (BOOL)isNativeLiveResize {
    return _hostView.inLiveResize
        || _hostView.window.inLiveResize
        || (_windowTrackingMonitor && _windowTrackingEdge != 0);
}

- (void)layoutNativeSubviews {
    if (!_hostView) {
        return;
    }
    NSRect bounds = _hostView.bounds;
    if (bounds.size.width <= 0.0 || bounds.size.height <= 0.0) {
        return;
    }

    NSTimeInterval now = NSDate.timeIntervalSinceReferenceDate;
    BOOL nativeLiveResize = [self isNativeLiveResize];
    BOOL wasResizeLikeLayout = _lastAppliedNativeLayoutWasLiveResize
        || _fullscreenTransitionActive
        || (_lightweightResizeSettleUntil > now);
    BOOL hasPreviousBounds = _lastAppliedNativeLayoutBounds.size.width > 1.0
        && _lastAppliedNativeLayoutBounds.size.height > 1.0;
    if (!_fullscreenTransitionActive && !nativeLiveResize && hasPreviousBounds && !NSEqualRects(bounds, _lastAppliedNativeLayoutBounds)) {
        double previousArea = _lastAppliedNativeLayoutBounds.size.width * _lastAppliedNativeLayoutBounds.size.height;
        double currentArea = bounds.size.width * bounds.size.height;
        double areaRatio = previousArea > 1.0 ? currentArea / previousArea : 1.0;
        CGFloat widthDelta = fabs(bounds.size.width - _lastAppliedNativeLayoutBounds.size.width);
        CGFloat heightDelta = fabs(bounds.size.height - _lastAppliedNativeLayoutBounds.size.height);
        if (areaRatio > 1.75 || areaRatio < 0.60 || widthDelta > 480.0 || heightDelta > 320.0) {
            [self activateFullscreenTransitionWithReason:@"layout-jump"];
        }
    }

    BOOL liveResize = nativeLiveResize || _fullscreenTransitionActive;
    BOOL settlingFromResize = !liveResize && wasResizeLikeLayout;
    if (liveResize
        && _lastAppliedNativeLayoutWasLiveResize
        && NSEqualRects(bounds, _lastAppliedNativeLayoutBounds)) {
        return;
    }
    if (liveResize || settlingFromResize) {
        _lightweightResizeSettleUntil = now + 0.45;
    }
    _lastAppliedNativeLayoutBounds = bounds;
    _lastAppliedNativeLayoutWasLiveResize = liveResize;

    [CATransaction begin];
    [CATransaction setDisableActions:YES];
    if (_videoView) {
        if (liveResize || settlingFromResize) {
            [_videoView setFullscreenTransitionActive:YES];
        }
        if (!NSEqualRects(_videoView.frame, bounds)) {
            _videoView.frame = bounds;
        }
        if (!liveResize && !settlingFromResize) {
            [_videoView setNeedsLayout:YES];
            [_videoView layoutSubtreeIfNeeded];
            [_videoView updateMetalLayerLayout];
        }
    }
    if (_webView) {
        BOOL immediateControlsLayout = _fullscreenTransitionActive || settlingFromResize || (!liveResize && !settlingFromResize);
        [self layoutControlsWebViewToBounds:bounds immediate:immediateControlsLayout];
    }
    [CATransaction commit];

    if (liveResize || settlingFromResize) {
        // The resize-mode layer only draws when asked. A paused player gets no
        // mpv frame callbacks, so redraw the current frame at the new size here.
        [_videoView scheduleRenderUpdate];
        if (_mpv) {
            [self schedulePostResizeRefreshWithReason:liveResize ? @"live-layout" : @"settle-layout"];
        }
        return;
    }

    CGSize currentDrawableSize = _videoView ? [_videoView drawableSize] : CGSizeZero;
    NSString *resizeKey = [NSString stringWithFormat:
        @"%@:%@:%@:%@",
        diagnosticRect(bounds),
        _videoView ? diagnosticRect(_videoView.frame) : @"none",
        _webView ? diagnosticRect(_webView.frame) : @"none",
        diagnosticSize(currentDrawableSize)
    ];
    if (!_lastResizeRefreshKey || ![_lastResizeRefreshKey isEqualToString:resizeKey]) {
        _lastResizeRefreshKey = resizeKey;
        if (_mpv) {
            [self schedulePostResizeRefreshWithReason:@"layout"];
        }
    }
}

- (void)hostViewFrameDidChange:(NSNotification *)notification {
    [self layoutNativeSubviews];
}

- (void)hostViewBoundsDidChange:(NSNotification *)notification {
    [self layoutNativeSubviews];
}

- (BOOL)notificationBelongsToHostWindow:(NSNotification *)notification {
    NSWindow *window = [notification.object isKindOfClass:[NSWindow class]] ? (NSWindow *)notification.object : nil;
    return window && _hostView.window && window == _hostView.window;
}

- (void)windowWillEnterFullScreen:(NSNotification *)notification {
    if (![self notificationBelongsToHostWindow:notification]) {
        return;
    }
    [self beginFullscreenTransitionWithReason:@"will-enter-fullscreen"];
}

- (void)windowDidEnterFullScreen:(NSNotification *)notification {
    if (![self notificationBelongsToHostWindow:notification]) {
        return;
    }
    [self finishFullscreenTransitionWithReason:@"did-enter-fullscreen"];
}

- (void)windowWillExitFullScreen:(NSNotification *)notification {
    if (![self notificationBelongsToHostWindow:notification]) {
        return;
    }
    [self beginFullscreenTransitionWithReason:@"will-exit-fullscreen"];
}

- (void)windowDidExitFullScreen:(NSNotification *)notification {
    if (![self notificationBelongsToHostWindow:notification]) {
        return;
    }
    [self finishFullscreenTransitionWithReason:@"did-exit-fullscreen"];
}

- (void)activateFullscreenTransitionWithReason:(NSString *)reason {
    _fullscreenTransitionActive = YES;
    [_fullscreenTransitionTimer invalidate];
    [_videoView setFullscreenTransitionActive:YES];
    _fullscreenTransitionTimer = [NSTimer scheduledTimerWithTimeInterval:1.25
                                                                  target:self
                                                                selector:@selector(handleFullscreenTransitionTimer:)
                                                                userInfo:reason ?: @"unknown"
                                                                 repeats:NO];
}

- (void)beginFullscreenTransitionWithReason:(NSString *)reason {
    [self activateFullscreenTransitionWithReason:reason];
    [self layoutNativeSubviews];
}

- (void)finishFullscreenTransitionWithReason:(NSString *)reason {
    if (!_fullscreenTransitionActive && !_fullscreenTransitionTimer) {
        return;
    }
    [_fullscreenTransitionTimer invalidate];
    _fullscreenTransitionTimer = nil;
    _fullscreenTransitionActive = NO;
    [self layoutNativeSubviews];
    [_resizeSettleTimer invalidate];
    _resizeSettleTimer = nil;
    if (_mpv) {
        NSString *refreshReason = [NSString stringWithFormat:@"fullscreen/%@", reason ?: @"unknown"];
        [self schedulePostResizeRefreshWithReason:refreshReason];
    }
}

- (void)handleFullscreenTransitionTimer:(NSTimer *)timer {
    [self finishFullscreenTransitionWithReason:[NSString stringWithFormat:@"timer/%@", timer.userInfo ?: @"unknown"]];
}

- (void)schedulePostResizeRefreshWithReason:(NSString *)reason {
    if (!_mpv || !_videoView) {
        return;
    }
    [_resizeSettleTimer invalidate];
    _resizeSettleTimer = [NSTimer scheduledTimerWithTimeInterval:0.35
                                                          target:self
                                                        selector:@selector(handleResizeSettleTimer:)
                                                        userInfo:reason ?: @"unknown"
                                                         repeats:NO];
}

- (void)handleResizeSettleTimer:(NSTimer *)timer {
    _resizeSettleTimer = nil;
    if (!_mpv || !_videoView) {
        return;
    }
    if ([self isNativeLiveResize] || _fullscreenTransitionActive) {
        [self schedulePostResizeRefreshWithReason:timer.userInfo ?: @"unknown"];
        return;
    }
    _lightweightResizeSettleUntil = 0.0;
    [self layoutControlsWebViewToBounds:_hostView.bounds immediate:YES];
    [_videoView setFullscreenTransitionActive:NO];
    [_videoView updateMetalLayerLayout];
    NSString *reason = [NSString stringWithFormat:@"resize-settled/%@", timer.userInfo ?: @"unknown"];
    [self configureHdrForCurrentScreenWithReason:reason force:NO];
}

- (void)startMpvWithSource:(NSString *)sourceUrl
               headerLines:(NSArray<NSString *> *)headerLines
               lavfOptions:(NSString *)lavfOptions
              playWhenReady:(BOOL)playWhenReady
           initialPositionMs:(long long)initialPositionMs
     initialProgressFraction:(float)initialProgressFraction
            decoderPriority:(int)decoderPriority {
    // libmpv requires LC_NUMERIC=C: non-"C" locales that use comma decimals
    // make mpv_create fail. The JVM formats numbers through java.util.Locale,
    // so this C-level change does not affect Java number formatting.
    if (setlocale(LC_NUMERIC, "C") == nullptr) {
        @throw [NSException exceptionWithName:@"PlayerBridgeError"
                                       reason:@"setlocale(LC_NUMERIC, \"C\") failed"
                                     userInfo:nil];
    }
    _mpv = mpv_create();
    if (!_mpv) {
        @throw [NSException exceptionWithName:@"PlayerBridgeError"
                                       reason:@"mpv_create failed"
                                     userInfo:nil];
    }
    _initialStartSeconds = initialPositionMs > 0 ? (double)initialPositionMs / 1000.0 : 0.0;

    mpv_request_log_messages(_mpv, "info");
    setMpvOptionString(_mpv, "config", "no");
    setMpvOptionString(_mpv, "osc", "no");
    setMpvOptionString(_mpv, "input-default-bindings", "yes");
    setMpvOptionString(_mpv, "input-vo-keyboard", "no");
    setMpvOptionString(_mpv, "keep-open", "yes");
    setMpvOptionString(_mpv, "sub-ass-override", "no");
    setMpvOptionString(_mpv, "volume-max", "200");
    setMpvOptionString(_mpv, "vo", "libmpv");
    setMpvOptionString(_mpv, "ao", "avfoundation,coreaudio,");
    setMpvOptionString(_mpv, "audio-channels", "auto");
    setMpvOptionString(_mpv, "stop-playback-on-init-failure", "no");
    setMpvOptionString(_mpv, "hwdec", "auto");
    setMpvOptionString(_mpv, "gpu-hwdec-interop", "auto");
    if (decoderPriority == 0) {
        setMpvOptionString(_mpv, "vd-lavc-software-fallback", "no");
    } else if (decoderPriority == 2) {
        setMpvOptionString(_mpv, "hwdec", "no");
        setMpvOptionString(_mpv, "vd-lavc-software-fallback", "yes");
    } else {
        setMpvOptionString(_mpv, "vd-lavc-software-fallback", "yes");
    }
    setMpvOptionString(_mpv, "vd-lavc-threads", "0");
    setMpvOptionString(_mpv, "target-colorspace-hint", "yes");
    setMpvOptionString(_mpv, "target-colorspace-hint-mode", "source");
    setMpvOptionString(_mpv, "target-colorspace-hint-strict", "no");
    setMpvOptionString(_mpv, "tone-mapping", "auto");
    setMpvOptionString(_mpv, "hdr-compute-peak", "no");
    setMpvOptionString(_mpv, "dither-depth", "auto");
    setMpvOptionString(_mpv, "demuxer-max-bytes", "150MiB");
    setMpvOptionString(
        _mpv,
        "stream-lavf-o",
        "reconnect=1,reconnect_on_network_error=1,reconnect_on_http_error=%23%408,429,500,502,503,504,reconnect_delay_max=15"
    );

    if (headerLines.count > 0) {
        NSMutableArray *escaped = [NSMutableArray arrayWithCapacity:headerLines.count];
        for (NSString *line in headerLines) {
            NSString *esc = [[line stringByReplacingOccurrencesOfString:@"\\" withString:@"\\\\"]
                             stringByReplacingOccurrencesOfString:@"," withString:@"\\,"];
            [escaped addObject:esc];
        }
        NSString *headers = [escaped componentsJoinedByString:@","];
        setMpvOptionString(_mpv, "http-header-fields", headers.UTF8String);
    }
    // ClearKey keys for FFmpeg's DASH/MP4/HLS demuxers (see clearKeyLavfOptions). Never logged.
    if (lavfOptions.length > 0) {
        setMpvOptionString(_mpv, "demuxer-lavf-o", lavfOptions.UTF8String);
    }

    int initResult = mpv_initialize(_mpv);
    if (initResult < 0) {
        NSString *reason = [NSString stringWithFormat:@"mpv_initialize failed: %s", mpv_error_string(initResult)];
        @throw [NSException exceptionWithName:@"PlayerBridgeError" reason:reason userInfo:nil];
    }
    [self startMpvEventDrain];

    NSString *renderError = nil;
    if (![_videoView createMpvRenderContext:_mpv error:&renderError]) {
        NSString *reason = renderError ?: @"mpv render context failed";
        @throw [NSException exceptionWithName:@"PlayerBridgeError" reason:reason userInfo:nil];
    }

    _audioErrorSeen = NO;
    std::vector<const char *> command = {"loadfile", sourceUrl.UTF8String};
    std::string loadOptions;
    if (initialPositionMs > 0 || initialProgressFraction > 0) {
        char startBuffer[64];
        if (initialPositionMs > 0) {
            snprintf(startBuffer, sizeof(startBuffer), "start=%.3f", (double)initialPositionMs / 1000.0);
        } else {
            snprintf(startBuffer, sizeof(startBuffer), "start=%.4f%%", initialProgressFraction * 100.0);
        }
        loadOptions = startBuffer;
        command.push_back("replace");
        command.push_back("-1");
        command.push_back(loadOptions.c_str());
    }
    command.push_back(NULL);
    int commandResult = mpv_command(_mpv, command.data());
    if (commandResult < 0) {
        NSString *reason = [NSString stringWithFormat:@"mpv loadfile failed: %s", mpv_error_string(commandResult)];
        @throw [NSException exceptionWithName:@"PlayerBridgeError" reason:reason userInfo:nil];
    }

    [self setPaused:!playWhenReady];
}

- (void)syncControls {
    if (!_webView || !_mpv) {
        return;
    }
    [self layoutNativeSubviews];
    [self focusControlsWebViewIfNeeded];
    if (_controlsSyncInFlight || !_mpvEventQueue) {
        return;
    }
    _controlsSyncInFlight = YES;

    mpv_handle *mpv = _mpv;
    dispatch_async(_mpvEventQueue, ^{
        @autoreleasepool {
            if (self->_mpv != mpv) {
                dispatch_async(dispatch_get_main_queue(), ^{
                    self->_controlsSyncInFlight = NO;
                });
                return;
            }

            uint64_t positionGeneration = [self cachedPositionGeneration];
            double duration = [self doubleProperty:"duration" fallback:0.0];
            double position = [self doubleProperty:"time-pos" fallback:0.0];
            double positionReadAt = CACurrentMediaTime();
            double volumeLevel = [self volume];
            double cacheAhead = [self cacheAheadSecondsForPosition:position];
            double bufferedPosition = (double)([self bufferedPositionMs] / 1000.0);
            BOOL paused = [self rawIsPaused];
            BOOL ended = [self rawIsEnded];
            BOOL loading = [self rawLoadingWithPaused:paused ended:ended duration:duration];
            double speed = [self rawSpeed];
            NSString *audioTracks = [self audioTracksJson] ?: @"[]";
            NSString *subtitleTracks = [self subtitleTracksJson] ?: @"[]";
            NSString *mediaTitle = [self stringProperty:"media-title" fallback:@""];
            NSString *gamma = [[self stringProperty:"video-params/gamma" fallback:@""] lowercaseString];
            NSString *primaries = [[self stringProperty:"video-params/primaries" fallback:@""] lowercaseString];
            [self updateCachedDuration:duration
                              position:position
                        positionReadAt:positionReadAt
                    positionGeneration:positionGeneration
                            cacheAhead:cacheAhead
                                paused:paused
                                 loading:loading
                                   ended:ended
                                   speed:speed];

            dispatch_async(dispatch_get_main_queue(), ^{
                self->_controlsSyncInFlight = NO;
                if (!self->_webView || self->_mpv != mpv) {
                    return;
                }
                [self applyHdrForPolledGamma:gamma primaries:primaries reason:@"sync" force:NO];
                [self updateNowPlayingWithTitle:mediaTitle
                                       duration:duration
                                       position:position
                                         paused:paused
                                          speed:speed];
                NSString *script = [NSString stringWithFormat:
                    @"window.playerUpdate({duration:%0.3f,position:%0.3f,bufferedPosition:%0.3f,volumeLevel:%0.3f,paused:%@,loading:%@,audioTracks:%@,subtitleTracks:%@})",
                    duration,
                    position,
                    bufferedPosition,
                    volumeLevel,
                    paused ? @"true" : @"false",
                    loading ? @"true" : @"false",
                    audioTracks,
                    subtitleTracks];
                [self->_webView evaluateJavaScript:script completionHandler:nil];
            });
        }
    });
}

- (void)configureHdrForCurrentScreenIfNeeded {
    [self configureHdrForCurrentScreenWithReason:@"legacy" force:NO];
}

- (void)configureHdrForCurrentScreenWithReason:(NSString *)reason force:(BOOL)force {
    if (!_mpv || !_videoView) {
        return;
    }
    NSString *gamma = [[self stringProperty:"video-params/gamma" fallback:@""] lowercaseString];
    NSString *primaries = [[self stringProperty:"video-params/primaries" fallback:@""] lowercaseString];
    if (gamma.length == 0 && primaries.length == 0) {
        return;
    }

    BOOL isPq = [gamma containsString:@"pq"]
        || [gamma containsString:@"2084"]
        || [gamma containsString:@"st2084"];
    BOOL isHlg = [gamma containsString:@"hlg"];
    double edrMax = [_videoView edrMax];
    double screenPeak = [_videoView hdrTargetPeakNits];
    BOOL hdrDetected = (isPq || isHlg) && edrMax > 1.0;
    NSString *targetPrimaries = hdrDetected && primaries.length > 0 ? primaries : @"auto";
    NSString *stateKey = [NSString stringWithFormat:
        @"%@:%@:%@:%0.2f:%0.0f",
        hdrDetected ? @"native-opengl-edr" : @"sdr",
        gamma ?: @"",
        targetPrimaries,
        edrMax,
        screenPeak
    ];
    if (!force && _lastConfiguredHdrKey && [_lastConfiguredHdrKey isEqualToString:stateKey]) {
        return;
    }
    _lastConfiguredHdrKey = stateKey;

    double targetPeakNits = normalizedHdrMetadataMaxNits(screenPeak);
    [_videoView configureExtendedDynamicRange:hdrDetected primaries:targetPrimaries targetPeakNits:targetPeakNits];
    NSString *targetTransfer = hdrDetected ? @"pq" : @"auto";
    NSString *toneMapping = hdrDetected ? @"" : @"auto";
    NSString *targetPeak = hdrDetected ? [NSString stringWithFormat:@"%.0f", targetPeakNits] : @"auto";
    [self setStringProperty:"target-colorspace-hint" value:@"yes"];
    [self setStringProperty:"target-colorspace-hint-mode" value:hdrDetected ? @"source" : @"target"];
    [self setStringProperty:"target-colorspace-hint-strict" value:@"no"];
    [self setStringProperty:"tone-mapping" value:toneMapping];
    [self setStringProperty:"hdr-compute-peak" value:@"no"];
    [self setStringProperty:"target-prim" value:targetPrimaries];
    [self setStringProperty:"target-trc" value:targetTransfer];
    [self setStringProperty:"target-peak" value:targetPeak];
}

- (void)applyHdrForPolledGamma:(NSString *)gamma primaries:(NSString *)primaries reason:(NSString *)reason force:(BOOL)force {
    if (!_mpv || !_videoView) {
        return;
    }
    NSString *normalizedGamma = [[gamma ?: @"" lowercaseString] stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
    NSString *normalizedPrimaries = [[primaries ?: @"" lowercaseString] stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
    if (normalizedGamma.length == 0 && normalizedPrimaries.length == 0) {
        return;
    }

    BOOL isPq = [normalizedGamma containsString:@"pq"]
        || [normalizedGamma containsString:@"2084"]
        || [normalizedGamma containsString:@"st2084"];
    BOOL isHlg = [normalizedGamma containsString:@"hlg"];
    double edrMax = [_videoView edrMax];
    double screenPeak = [_videoView hdrTargetPeakNits];
    BOOL hdrDetected = (isPq || isHlg) && edrMax > 1.0;
    NSString *targetPrimaries = hdrDetected && normalizedPrimaries.length > 0 ? normalizedPrimaries : @"auto";
    NSString *stateKey = [NSString stringWithFormat:
        @"%@:%@:%@:%0.2f:%0.0f",
        hdrDetected ? @"native-opengl-edr" : @"sdr",
        normalizedGamma ?: @"",
        targetPrimaries,
        edrMax,
        screenPeak
    ];
    if (!force && _lastConfiguredHdrKey && [_lastConfiguredHdrKey isEqualToString:stateKey]) {
        return;
    }
    _lastConfiguredHdrKey = stateKey;

    double targetPeakNits = normalizedHdrMetadataMaxNits(screenPeak);
    [_videoView configureExtendedDynamicRange:hdrDetected primaries:targetPrimaries targetPeakNits:targetPeakNits];

    NSString *targetTransfer = hdrDetected ? @"pq" : @"auto";
    NSString *toneMapping = hdrDetected ? @"" : @"auto";
    NSString *targetPeak = hdrDetected ? [NSString stringWithFormat:@"%.0f", targetPeakNits] : @"auto";
    mpv_handle *mpv = _mpv;
    dispatch_queue_t queue = _mpvEventQueue;
    if (queue) {
        dispatch_async(queue, ^{
            if (self->_mpv != mpv) {
                return;
            }
            mpv_set_property_string(mpv, "target-colorspace-hint", "yes");
            mpv_set_property_string(mpv, "target-colorspace-hint-mode", hdrDetected ? "source" : "target");
            mpv_set_property_string(mpv, "target-colorspace-hint-strict", "no");
            mpv_set_property_string(mpv, "tone-mapping", toneMapping.UTF8String);
            mpv_set_property_string(mpv, "hdr-compute-peak", "no");
            mpv_set_property_string(mpv, "target-prim", targetPrimaries.UTF8String);
            mpv_set_property_string(mpv, "target-trc", targetTransfer.UTF8String);
            mpv_set_property_string(mpv, "target-peak", targetPeak.UTF8String);
        });
    }
}

- (JNIEnv *)jniEnvDidAttach:(BOOL *)didAttach {
    if (didAttach) {
        *didAttach = NO;
    }
    if (!_javaVm) {
        return nullptr;
    }

    JNIEnv *env = nullptr;
    jint status = _javaVm->GetEnv((void **)&env, JNI_VERSION_1_6);
    if (status == JNI_OK) {
        return env;
    }
    if (status != JNI_EDETACHED) {
        return nullptr;
    }
    if (_javaVm->AttachCurrentThread((void **)&env, nullptr) != JNI_OK) {
        return nullptr;
    }
    if (didAttach) {
        *didAttach = YES;
    }
    return env;
}

- (void)sendPlayerLog:(const char *)prefix level:(int)level text:(const char *)text {
    if (!_eventSink || !_logMethod || !text) {
        return;
    }
    NSString *prefixString = prefix ? [NSString stringWithUTF8String:prefix] : nil;
    NSString *textString = [NSString stringWithUTF8String:text];
    if (!textString) {
        return;
    }

    BOOL didAttach = NO;
    JNIEnv *env = [self jniEnvDidAttach:&didAttach];
    if (!env) {
        return;
    }

    jstring prefixText = javaStringFromNSString(env, prefixString ?: @"");
    jstring messageText = javaStringFromNSString(env, textString);
    env->CallVoidMethod(_eventSink, _logMethod, prefixText, (jint)level, messageText);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    if (prefixText) {
        env->DeleteLocalRef(prefixText);
    }
    if (messageText) {
        env->DeleteLocalRef(messageText);
    }
    if (didAttach) {
        _javaVm->DetachCurrentThread();
    }
}

- (void)sendPlayerEvent:(NSString *)type value:(double)value {
    if (!_eventSink || !_eventMethod) {
        return;
    }

    BOOL didAttach = NO;
    JNIEnv *env = [self jniEnvDidAttach:&didAttach];
    if (!env) {
        return;
    }

    jstring eventType = env->NewStringUTF(type.UTF8String);
    env->CallVoidMethod(_eventSink, _eventMethod, eventType, (jdouble)value);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    if (eventType) {
        env->DeleteLocalRef(eventType);
    }
    if (didAttach) {
        _javaVm->DetachCurrentThread();
    }
}

- (void)updateControlsJson:(NSString *)controlsJson {
    if (!_webView) {
        return;
    }
    if (!controlsJson) {
        return;
    }
    _pendingControlsJson = [controlsJson copy];
    [self flushPendingControlsJsonIfReady];
}

- (void)sendSeekPreviewJson:(NSString *)payloadJson {
    if (!payloadJson) {
        return;
    }
    NSString *literal = javaScriptStringLiteral(payloadJson);
    NSString *script = [NSString stringWithFormat:
        @"(function(){if(!window.playerSeekPreview)return 'missing';window.playerSeekPreview(JSON.parse(%@));return 'applied';})()",
        literal];
    dispatch_async(dispatch_get_main_queue(), ^{
        if (!self->_webView || !self->_controlsWebReady) {
            return;
        }
        [self->_webView evaluateJavaScript:script completionHandler:nil];
    });
}

- (void)flushPendingControlsJsonIfReady {
    if (!_webView || !_pendingControlsJson) {
        return;
    }
    if (!_controlsWebReady) {
        return;
    }
    NSString *controlsJson = [_pendingControlsJson copy];
    NSString *jsonString = javaScriptStringLiteral(controlsJson);
    NSString *script = [NSString stringWithFormat:
        @"(function(){if(!window.playerControls)return 'missing';window.playerControls(JSON.parse(%@));return 'applied';})()",
        jsonString];
    [_webView evaluateJavaScript:script completionHandler:^(id _Nullable jsResult, NSError * _Nullable error) {
        if (error) {
            NSLog(@"[nuvio-bridge] controls eval failed: %@", error.localizedDescription);
            return;
        }
        NSString *resultText = [jsResult isKindOfClass:[NSString class]] ? (NSString *)jsResult : @"unknown";
        if ([resultText isEqualToString:@"missing"]) {
            _controlsWebReady = NO;
            return;
        }
        if (_pendingControlsJson && [_pendingControlsJson isEqualToString:controlsJson]) {
            _pendingControlsJson = nil;
        }
    }];
}

- (void)shutdown {
    [[NSNotificationCenter defaultCenter] removeObserver:self];
    [_timer invalidate];
    _timer = nil;
    [_resizeSettleTimer invalidate];
    _resizeSettleTimer = nil;
    [_fullscreenTransitionTimer invalidate];
    _fullscreenTransitionTimer = nil;
    [_controlsResizeEndTimer invalidate];
    _controlsResizeEndTimer = nil;
    [self endWindowTracking];
    if (_playerKeyMonitor) {
        [NSEvent removeMonitor:_playerKeyMonitor];
        _playerKeyMonitor = nil;
    }
    [self deactivateRemoteCommands];
    _controlsWebReady = NO;
    _pendingControlsJson = nil;
    if (_mpvEventQueue) {
        dispatch_sync(_mpvEventQueue, ^{});
    }
    [self stopMpvEventDrain];
    [_videoView destroyMpvRenderContext];
    if (_mpv) {
        mpv_terminate_destroy(_mpv);
        _mpv = NULL;
    }
    [_webView.configuration.userContentController removeScriptMessageHandlerForName:@"player"];
    [_webView removeFromSuperview];
    [_videoView removeFromSuperview];
    _webView = nil;
    _videoView = nil;
    _scriptHandler = nil;
    if (_eventSink) {
        BOOL didAttach = NO;
        JNIEnv *env = [self jniEnvDidAttach:&didAttach];
        if (env) {
            env->DeleteGlobalRef(_eventSink);
        }
        if (didAttach) {
            _javaVm->DetachCurrentThread();
        }
        _eventSink = nullptr;
    }
    _eventMethod = nullptr;
    _logMethod = nullptr;
    _javaVm = nullptr;
}

- (void)setPaused:(BOOL)paused {
    if (!_mpv) return;
    int flag = paused ? 1 : 0;
    mpv_set_property(_mpv, "pause", MPV_FORMAT_FLAG, &flag);
    [self storeCachedPosition:[self estimatedPositionSeconds] at:CACurrentMediaTime()];
    _cachedPaused.store(paused);
}

- (BOOL)isPaused {
    return _cachedPaused.load();
}

- (BOOL)rawIsPaused {
    if (!_mpv) return _cachedPaused.load();
    int flag = 1;
    mpv_get_property(_mpv, "pause", MPV_FORMAT_FLAG, &flag);
    return flag != 0;
}

- (void)seekToMilliseconds:(long long)positionMs {
    if (!_mpv) return;
    std::string seconds = std::to_string((double)positionMs / 1000.0);
    const char *command[] = {"seek", seconds.c_str(), "absolute+exact", NULL};
    mpv_command(_mpv, command);
    [self storeCachedPosition:(double)positionMs / 1000.0 at:CACurrentMediaTime()];
}

- (void)seekByMilliseconds:(long long)offsetMs {
    if (!_mpv) return;
    std::string seconds = std::to_string((double)offsetMs / 1000.0);
    const char *command[] = {"seek", seconds.c_str(), "relative+exact", NULL};
    mpv_command(_mpv, command);
    [self storeCachedPosition:[self estimatedPositionSeconds] + ((double)offsetMs / 1000.0) at:CACurrentMediaTime()];
}

- (void)setSpeed:(double)speed {
    if (!_mpv) return;
    double clamped = fmax(0.25, fmin(4.0, speed));
    const bool flushBufferedAudio = _aoIsAvfoundation.load() && ![self isPaused] &&
        fabs(clamped - _cachedSpeed.load()) >= 0.25 && [self flagProperty:"seekable" fallback:NO];
    if (mpv_set_property(_mpv, "speed", MPV_FORMAT_DOUBLE, &clamped) < 0) return;
    if (flushBufferedAudio) {
        const char *command[] = {"seek", "0", "relative+exact", nullptr};
        mpv_command_async(_mpv, 0, command);
    }
    [self storeCachedPosition:[self estimatedPositionSeconds] at:CACurrentMediaTime()];
    _cachedSpeed.store(clamped);
}

- (double)speed {
    return _cachedSpeed.load();
}

- (double)rawSpeed {
    return [self doubleProperty:"speed" fallback:_cachedSpeed.load()];
}

static void nuvioMpvWakeup(void *ctx) {
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)ctx;
    [player scheduleMpvEventDrain];
}

- (void)startMpvEventDrain {
    mpv_handle *mpv = _mpv;
    if (!mpv) return;
    _mpvDrainStopped.store(false);
    mpv_observe_property(mpv, 2, "current-ao", MPV_FORMAT_STRING);
    mpv_observe_property(mpv, 3, "current-tracks/sub/codec", MPV_FORMAT_STRING);
    mpv_set_wakeup_callback(mpv, nuvioMpvWakeup, (__bridge void *)self);
}

- (void)scheduleMpvEventDrain {
    if (_mpvDrainStopped.load()) return;
    dispatch_queue_t queue = _mpvDrainQueue;
    if (!queue) return;
    dispatch_async(queue, ^{
        [self drainMpvEvents];
    });
}

- (void)drainMpvEvents {
    if (_mpvDrainStopped.load()) return;
    mpv_handle *mpv = _mpv;
    if (!mpv) return;
    for (;;) {
        mpv_event *event = mpv_wait_event(mpv, 0);
        if (!event || event->event_id == MPV_EVENT_NONE) break;
        switch (event->event_id) {
            case MPV_EVENT_LOG_MESSAGE: {
                const auto *message = static_cast<const mpv_event_log_message *>(event->data);
                if (message) {
                    if (message->log_level <= MPV_LOG_LEVEL_ERROR) {
                        NSString *prefix = message->prefix ? [NSString stringWithUTF8String:message->prefix] : @"";
                        NSString *text = message->text ? [NSString stringWithUTF8String:message->text] : @"";
                        NSString *lowerText = text.lowercaseString;
                        if ([prefix hasPrefix:@"ad"] || [prefix hasPrefix:@"ao"] ||
                            [lowerText containsString:@"audio decoder"] || [lowerText containsString:@"audio output"]) {
                            _audioErrorSeen = YES;
                        }
                    }
                    [self sendPlayerLog:message->prefix level:message->log_level text:message->text];
                }
                break;
            }
            case MPV_EVENT_END_FILE: {
                const auto *end = static_cast<const mpv_event_end_file *>(event->data);
                if (end && end->reason == MPV_END_FILE_REASON_ERROR) {
                    [self sendPlayerEvent:(_audioErrorSeen ? @"mpvEndFileAudioError" : @"mpvEndFileError") value:end->error];
                }
                break;
            }
            case MPV_EVENT_PROPERTY_CHANGE: {
                mpv_event_property *prop = (mpv_event_property *)event->data;
                if (event->reply_userdata == 2 && prop && prop->format == MPV_FORMAT_STRING) {
                    const char *ao = prop->data ? *(const char **)prop->data : NULL;
                    BOOL isAvf = ao && strcmp(ao, "avfoundation") == 0;
                    BOOL was = _aoIsAvfoundation.exchange(isAvf);
                    if (isAvf && !was) {
                        // The AO just came up: move the requested level onto the
                        // renderer volume now, so the first user change later does
                        // not have to migrate it (which would dip audibly while the
                        // old softvol drained out of the renderer's queue).
                        [self applyVolumeSplit:_requestedVolumePercent.load()];
                    }
                } else if (event->reply_userdata == 3) {
                    [self syncSubtitleTrackOverride];
                }
                break;
            }
            default:
                break;
        }
    }
}

- (void)stopMpvEventDrain {
    _mpvDrainStopped.store(true);
    if (_mpv) {
        mpv_set_wakeup_callback(_mpv, NULL, NULL);
    }
    if (_mpvDrainQueue) {
        dispatch_sync(_mpvDrainQueue, ^{});
    }
}

- (void)adjustVolume:(double)delta {
    if (!_mpv) return;
    double current = [self volume] * 100.0;
    [self writeVolumePercent:current + delta];
}

- (void)setVolume:(double)level {
    if (!_mpv) return;
    [self writeVolumePercent:level * 100.0];
}

/**
 * Posts the write straight to the mpv core from whatever thread asked.
 *
 * mpv_set_property_async enqueues the request and returns — unlike
 * mpv_set_property it never waits on the core — so there is nothing to move off
 * the calling thread.
 *
 * In particular this must NOT be dispatched to _mpvEventQueue. That queue is
 * serial and also carries the 500ms syncControls batch, which makes a dozen
 * *blocking* property reads (track lists, HDR params). Queueing a volume write
 * behind that batch reintroduces exactly the latency this path exists to remove,
 * and during a sustained scroll the whole gesture serialises behind it.
 */
- (void)writeVolumePercent:(double)percent {
    double next = fmax(0.0, fmin(kMaxVolumePercent, percent));
    _requestedVolumePercent.store(next);
    [self applyVolumeSplit:next];
}

/**
 * Applies a requested level to mpv.
 *
 * With avfoundation the audible path is: softvol gain -> mpv buffer ->
 * AVSampleBufferAudioRenderer's queue -> output. mpv reports that AO as
 * "device buffer: 96000 samples" plus a 96000-sample soft buffer — at 48 kHz
 * that is up to ~4 s of audio already carrying the old gain, which is how long a
 * softvol change took to become audible. The renderer's own volume applies at
 * the output instantly, and mpv exposes it as ao-volume (0..100). So the
 * 0..100% part of the level rides ao-volume and softvol stays at unity; only
 * the boost above 100% goes through softvol, where the lag is tolerable.
 *
 * With any other AO everything goes through softvol, as before.
 */
- (void)applyVolumeSplit:(double)percent {
    mpv_handle *mpv = _mpv;
    if (!mpv) return;
    if (_aoIsAvfoundation.load()) {
        double device = fmin(100.0, percent);
        double soft = fmax(100.0, percent);
        mpv_set_property_async(mpv, 0, "ao-volume", MPV_FORMAT_DOUBLE, &device);
        mpv_set_property_async(mpv, 0, "volume", MPV_FORMAT_DOUBLE, &soft);
    } else {
        mpv_set_property_async(mpv, 0, "volume", MPV_FORMAT_DOUBLE, &percent);
    }
}

- (double)volume {
    double soft = [self doubleProperty:"volume" fallback:100.0];
    double device = _aoIsAvfoundation.load() ? [self doubleProperty:"ao-volume" fallback:100.0] : 100.0;
    return fmax(0.0, fmin(kMaxVolumePercent, soft * device / 100.0)) / 100.0;
}

- (void)setResizeMode:(int)mode {
    if (!_mpv) return;
    NSString *panscan = @"0.0";
    NSString *keepAspect = @"yes";
    switch (mode) {
        case 1:
        case 2:
            panscan = @"1.0";
            break;
        case 3:
            keepAspect = @"no";
            break;
        default:
            break;
    }

    dispatch_queue_t queue = _mpvEventQueue;
    if (!queue) {
        [self setStringProperty:"keepaspect" value:keepAspect];
        [self setStringProperty:"panscan" value:panscan];
        [self setStringProperty:"video-unscaled" value:@"no"];
        return;
    }

    dispatch_async(queue, ^{
        mpv_handle *mpv = self->_mpv;
        if (!mpv) {
            return;
        }
        mpv_set_property_string(mpv, "keepaspect", keepAspect.UTF8String);
        mpv_set_property_string(mpv, "panscan", panscan.UTF8String);
        mpv_set_property_string(mpv, "video-unscaled", "no");
    });
}

- (long long)durationMs {
    return (long long)llround(fmax(_cachedDurationSeconds.load(), 0.0) * 1000.0);
}

- (long long)positionMs {
    return (long long)llround(fmax([self estimatedPositionSeconds], 0.0) * 1000.0);
}

- (void)storeCachedPosition:(double)seconds at:(double)stamp {
    std::lock_guard<std::mutex> guard(_cachedPositionLock);
    _cachedPositionSeconds.store(std::isfinite(seconds) ? fmax(seconds, 0.0) : 0.0);
    _cachedPositionStamp = stamp;
    _cachedPositionGeneration += 1;
}

- (uint64_t)cachedPositionGeneration {
    std::lock_guard<std::mutex> guard(_cachedPositionLock);
    return _cachedPositionGeneration;
}

- (double)estimatedPositionSeconds {
    double position = 0.0;
    double stamp = 0.0;
    {
        std::lock_guard<std::mutex> guard(_cachedPositionLock);
        position = _cachedPositionSeconds.load();
        stamp = _cachedPositionStamp;
    }
    if (!_cachedPaused.load() && !_cachedLoading.load() && !_cachedEnded.load()) {
        position += fmin(fmax(CACurrentMediaTime() - stamp, 0.0), 1.0) * _cachedSpeed.load();
    }
    double duration = _cachedDurationSeconds.load();
    return duration > 0.0 ? fmin(position, duration) : position;
}

- (double)rawPositionSeconds {
    double position = [self doubleProperty:"time-pos" fallback:0.0];
    return std::isfinite(position) ? fmax(position, 0.0) : 0.0;
}

- (double)effectiveCachePositionSeconds {
    double position = [self rawPositionSeconds];
    if (_initialStartSeconds > 0.0 && position + 5.0 < _initialStartSeconds) {
        return _initialStartSeconds;
    }
    return position;
}

- (double)cacheAheadSeconds {
    return [self cacheAheadSecondsForPosition:[self rawPositionSeconds]];
}

- (double)cacheAheadSecondsForPosition:(double)position {
    double safePosition = std::isfinite(position) ? fmax(position, 0.0) : 0.0;
    double effectivePosition = safePosition;
    if (_initialStartSeconds > 0.0 && safePosition + 5.0 < _initialStartSeconds) {
        effectivePosition = _initialStartSeconds;
    }
    double cacheTime = [self doubleProperty:"demuxer-cache-time" fallback:0.0];
    if (std::isfinite(cacheTime) && cacheTime > 0.0) {
        if (cacheTime >= effectivePosition - 5.0) {
            return fmax(cacheTime - effectivePosition, 0.0);
        }
        return fmax(cacheTime - safePosition, 0.0);
    }

    double cacheDuration = [self doubleProperty:"demuxer-cache-duration" fallback:0.0];
    if (std::isfinite(cacheDuration) && cacheDuration > 0.0) {
        return cacheDuration;
    }

    return 0.0;
}

- (long long)bufferedPositionMs {
    double bufferedPosition = _cachedPositionSeconds.load() + _cachedCacheAheadSeconds.load();
    return (long long)llround(fmax(bufferedPosition, 0.0) * 1000.0);
}

- (BOOL)isLoading {
    return _cachedLoading.load();
}

- (BOOL)rawLoadingWithPaused:(BOOL)paused ended:(BOOL)eofReached duration:(double)duration {
    BOOL idle = [self flagProperty:"core-idle" fallback:YES];
    BOOL bufferingCache = [self flagProperty:"paused-for-cache" fallback:NO];
    BOOL fileReady = duration > 0.0
        || [self int64Property:"track-list/count" fallback:0] > 0;
    return !fileReady || (idle && !paused && !eofReached) || bufferingCache;
}

- (BOOL)isEnded {
    return _cachedEnded.load();
}

- (BOOL)rawIsEnded {
    return [self flagProperty:"eof-reached" fallback:_cachedEnded.load()];
}

- (void)updateCachedDuration:(double)duration
                    position:(double)position
              positionReadAt:(double)positionReadAt
          positionGeneration:(uint64_t)positionGeneration
                  cacheAhead:(double)cacheAhead
                      paused:(BOOL)paused
                     loading:(BOOL)loading
                       ended:(BOOL)ended
                       speed:(double)speed {
    _cachedDurationSeconds.store(std::isfinite(duration) ? fmax(duration, 0.0) : 0.0);
    _cachedCacheAheadSeconds.store(std::isfinite(cacheAhead) ? fmax(cacheAhead, 0.0) : 0.0);
    _cachedLoading.store(loading);
    _cachedEnded.store(ended);
    std::lock_guard<std::mutex> guard(_cachedPositionLock);
    if (_cachedPositionGeneration != positionGeneration) return;
    _cachedPositionSeconds.store(std::isfinite(position) ? fmax(position, 0.0) : 0.0);
    _cachedPositionStamp = positionReadAt;
    _cachedSpeed.store(std::isfinite(speed) ? fmax(0.25, fmin(4.0, speed)) : 1.0);
    _cachedPaused.store(paused);
}

- (NSString *)audioTracksJson {
    return [self tracksJsonForType:@"audio"];
}

- (NSString *)subtitleTracksJson {
    return [self tracksJsonForType:@"sub"];
}

- (void)selectAudioTrackId:(int)trackId {
    if (!_mpv) return;
    if (trackId < 0) {
        mpv_set_property_string(_mpv, "aid", "no");
        return;
    }
    int64_t id = trackId;
    mpv_set_property(_mpv, "aid", MPV_FORMAT_INT64, &id);
}

- (void)setAudioLanguages:(NSString *)languages {
    if (!_mpv) return;
    mpv_set_property_string(_mpv, "alang", languages.UTF8String);
    mpv_set_property_string(_mpv, "aid", "auto");
}

- (void)selectSubtitleTrackId:(int)trackId {
    if (!_mpv) return;
    if (trackId < 0) {
        [self setStringProperty:"sid" value:@"no"];
        return;
    }
    int64_t id = trackId;
    mpv_set_property(_mpv, "sid", MPV_FORMAT_INT64, &id);
}

- (void)addSubtitleUrl:(NSString *)url {
    if (!_mpv || url.length == 0) return;
    [self command:@[@"sub-add", url, @"select"]];
}

- (void)removeExternalSubtitles {
    if (!_mpv) return;
    [self removeExternalSubtitleTracks];
    [self setStringProperty:"sid" value:@"no"];
}

- (void)removeExternalSubtitlesAndSelect:(int)trackId {
    if (!_mpv) return;
    [self removeExternalSubtitleTracks];
    if (trackId >= 0) {
        [self selectSubtitleTrackId:trackId];
    } else {
        [self setStringProperty:"sid" value:@"no"];
    }
}

- (void)setSubtitleVisible:(BOOL)visible {
    if (!_mpv) return;
    [self setStringProperty:"sub-visibility" value:visible ? @"yes" : @"no"];
}

- (void)setSubtitleDelayMs:(int)delayMs {
    if (!_mpv) return;
    int clamped = MAX(-60000, MIN(60000, delayMs));
    double delaySeconds = (double)clamped / 1000.0;
    mpv_set_property(_mpv, "sub-delay", MPV_FORMAT_DOUBLE, &delaySeconds);
}

- (void)applySubtitleAppearanceWithFont:(NSString *)font
                              fontsDir:(NSString *)fontsDir
                           shadowColor:(NSString *)shadowColor
                          shadowOffset:(double)shadowOffset
                            shadowBlur:(double)shadowBlur {
    if (!_mpv) return;
    if (fontsDir.length > 0) [self setStringProperty:"sub-fonts-dir" value:fontsDir];
    [self setStringProperty:"sub-font" value:font];
    [self setStringProperty:"sub-shadow-color" value:shadowColor];
    mpv_set_property(_mpv, "sub-shadow-offset", MPV_FORMAT_DOUBLE, &shadowOffset);
    mpv_set_property(_mpv, "sub-blur", MPV_FORMAT_DOUBLE, &shadowBlur);
}

- (void)applySubtitleStyleWithTextColor:(NSString *)textColor
                        backgroundColor:(NSString *)backgroundColor
                            outlineColor:(NSString *)outlineColor
                             outlineSize:(double)outlineSize
                                    bold:(BOOL)bold
                                fontSize:(double)fontSize
                                  subPos:(int)subPos
                               useLibass:(BOOL)useLibass
                                stripSdh:(BOOL)stripSdh {
    if (!_mpv) return;
    std::lock_guard<std::mutex> styleLock(_subtitleStyleMutex);
    double size = MAX(18.0, MIN(120.0, fontSize));
    int64_t position = MAX(0, MIN(150, subPos));
    double outline = MAX(0.0, MIN(8.0, outlineSize));
    NSString *resolvedTextColor = textColor ?: @"#FFFFFFFF";
    NSString *resolvedBackgroundColor = backgroundColor ?: @"#00000000";
    NSString *resolvedOutlineColor = outlineColor ?: @"#FF000000";

    BOOL firstApply = !_hasAppliedSubtitleStyle;
    BOOL modeChanged = firstApply || _appliedSubtitleUseLibass != useLibass;
    BOOL sizeChanged = firstApply || _appliedSubtitleFontSize != size;
    BOOL boldChanged = firstApply || _appliedSubtitleBold != bold;
    BOOL textColorChanged = firstApply || ![_appliedSubtitleTextColor isEqualToString:resolvedTextColor];
    BOOL backgroundColorChanged =
        firstApply || ![_appliedSubtitleBackgroundColor isEqualToString:resolvedBackgroundColor];
    BOOL outlineColorChanged =
        firstApply || ![_appliedSubtitleOutlineColor isEqualToString:resolvedOutlineColor];
    BOOL outlineSizeChanged = firstApply || _appliedSubtitleOutlineSize != outline;
    BOOL stripSdhChanged = firstApply || _appliedSubtitleStripSdh != stripSdh;

    _appliedSubtitleUseLibass = useLibass;
    _appliedSubtitleBold = bold;
    _appliedSubtitleFontSize = size;
    _appliedSubtitleRawPosition = position;
    _hasAppliedSubtitleStyle = YES;

    BOOL assModeChanged = [self syncSubtitleTrackOverrideLocked:firstApply];

    if (firstApply || sizeChanged || assModeChanged) {
        mpv_set_property(_mpv, "sub-font-size", MPV_FORMAT_DOUBLE, &size);
    }

    {
        if (modeChanged || assModeChanged || textColorChanged) {
            [self setStringProperty:"sub-color" value:resolvedTextColor];
        }
        if (modeChanged || assModeChanged || backgroundColorChanged) {
            [self setStringProperty:"sub-back-color" value:resolvedBackgroundColor];
            [self setStringProperty:"sub-border-style"
                              value:[resolvedBackgroundColor hasPrefix:@"#00"] ? @"outline-and-shadow" : @"background-box"];
        }
        if (modeChanged || assModeChanged || outlineColorChanged) {
            [self setStringProperty:"sub-outline-color" value:resolvedOutlineColor];
        }
        if (modeChanged || assModeChanged || boldChanged) {
            [self setStringProperty:"sub-bold" value:bold ? @"yes" : @"no"];
        }
        if (modeChanged || assModeChanged || outlineSizeChanged) {
            mpv_set_property(_mpv, "sub-outline-size", MPV_FORMAT_DOUBLE, &outline);
        }
    }
    if (stripSdhChanged) {
        [self setStringProperty:"sub-filter-sdh" value:stripSdh ? @"yes" : @"no"];
        [self setStringProperty:"sub-filter-sdh-harder" value:stripSdh ? @"yes" : @"no"];
    }

    _appliedSubtitleTextColor = resolvedTextColor;
    _appliedSubtitleBackgroundColor = resolvedBackgroundColor;
    _appliedSubtitleOutlineColor = resolvedOutlineColor;
    _appliedSubtitleOutlineSize = outline;
    _appliedSubtitleStripSdh = stripSdh;
}

- (void)syncSubtitleTrackOverride {
    if (!_mpv) return;
    std::lock_guard<std::mutex> styleLock(_subtitleStyleMutex);
    if (!_hasAppliedSubtitleStyle) return;
    [self syncSubtitleTrackOverrideLocked:NO];
}

- (BOOL)syncSubtitleTrackOverrideLocked:(BOOL)force {
    if (!_mpv) return NO;
    NSString *subCodec = [[[self stringProperty:"current-tracks/sub/codec" fallback:@""]
        stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet] lowercaseString];
    BOOL isAss = [subCodec isEqualToString:@"ass"] || [subCodec isEqualToString:@"ssa"];
    double assScale = _appliedSubtitleFontSize / 54.0;
    NSString *assOverride = !isAss
        ? @"no"
        : (!_appliedSubtitleUseLibass ? @"force" : (fabs(assScale - 1.0) <= 0.001 ? @"no" : @"scale"));
    double effectiveScale = [assOverride isEqualToString:@"scale"] ? assScale : 1.0;
    int64_t effectivePosition = [assOverride isEqualToString:@"scale"] ? 100 : _appliedSubtitleRawPosition;
    NSString *styleOverride = [assOverride isEqualToString:@"force"]
        ? (_appliedSubtitleBold ? @"Bold=1" : @"Bold=0")
        : @"";

    BOOL overrideChanged = force || ![_appliedSubtitleAssOverride isEqualToString:assOverride];
    BOOL styleOverrideChanged = force || overrideChanged || ![_appliedSubtitleAssStyleOverride isEqualToString:styleOverride];
    BOOL scaleChanged = force || _appliedSubtitleScale != effectiveScale;
    BOOL positionChanged = force || _appliedSubtitlePosition != effectivePosition;

    if (overrideChanged) {
        [self setStringProperty:"sub-ass-override" value:assOverride];
    }
    if (styleOverrideChanged) {
        const char *styleOverridesCommand[] = {
            "change-list",
            "sub-ass-style-overrides",
            styleOverride.length == 0 ? "clr" : "set",
            styleOverride.length == 0 ? "" : styleOverride.UTF8String,
            NULL
        };
        mpv_command(_mpv, styleOverridesCommand);
    }
    if (scaleChanged) {
        mpv_set_property(_mpv, "sub-scale", MPV_FORMAT_DOUBLE, &effectiveScale);
    }
    if (positionChanged) {
        mpv_set_property(_mpv, "sub-pos", MPV_FORMAT_INT64, &effectivePosition);
    }

    _appliedSubtitleAssOverride = assOverride;
    _appliedSubtitleAssStyleOverride = styleOverride;
    _appliedSubtitleScale = effectiveScale;
    _appliedSubtitlePosition = effectivePosition;
    return overrideChanged;
}

- (double)doubleProperty:(const char *)name fallback:(double)fallback {
    if (!_mpv) return fallback;
    double value = fallback;
    if (mpv_get_property(_mpv, name, MPV_FORMAT_DOUBLE, &value) < 0) {
        return fallback;
    }
    return value;
}

- (long long)int64Property:(const char *)name fallback:(long long)fallback {
    if (!_mpv) return fallback;
    int64_t value = fallback;
    if (mpv_get_property(_mpv, name, MPV_FORMAT_INT64, &value) < 0) {
        return fallback;
    }
    return value;
}

- (BOOL)flagProperty:(const char *)name fallback:(BOOL)fallback {
    if (!_mpv) return fallback;
    int flag = fallback ? 1 : 0;
    if (mpv_get_property(_mpv, name, MPV_FORMAT_FLAG, &flag) < 0) {
        return fallback;
    }
    return flag != 0;
}

- (NSString *)stringProperty:(const char *)name fallback:(NSString *)fallback {
    if (!_mpv) return fallback ?: @"";
    char *value = nullptr;
    if (mpv_get_property(_mpv, name, MPV_FORMAT_STRING, &value) < 0 || !value) {
        return fallback ?: @"";
    }
    NSString *result = [NSString stringWithUTF8String:value] ?: (fallback ?: @"");
    mpv_free(value);
    return result;
}

- (void)setStringProperty:(const char *)name value:(NSString *)value {
    if (!_mpv) return;
    mpv_set_property_string(_mpv, name, (value ?: @"").UTF8String);
}

- (void)command:(NSArray<NSString *> *)args {
    if (!_mpv || args.count == 0) return;
    std::vector<const char *> cargs;
    cargs.reserve(args.count + 1);
    for (NSString *arg in args) {
        cargs.push_back((arg ?: @"").UTF8String);
    }
    cargs.push_back(nullptr);
    mpv_command(_mpv, cargs.data());
}

- (void)removeExternalSubtitleTracks {
    long long count = [self int64Property:"track-list/count" fallback:0];
    if (count <= 0) return;
    for (long long index = count - 1; index >= 0; index--) {
        NSString *typeKey = [NSString stringWithFormat:@"track-list/%lld/type", index];
        NSString *externalKey = [NSString stringWithFormat:@"track-list/%lld/external", index];
        NSString *idKey = [NSString stringWithFormat:@"track-list/%lld/id", index];
        NSString *type = [self stringProperty:typeKey.UTF8String fallback:@""];
        BOOL external = [self flagProperty:externalKey.UTF8String fallback:NO];
        if ([type isEqualToString:@"sub"] && external) {
            long long trackId = [self int64Property:idKey.UTF8String fallback:-1];
            if (trackId >= 0) {
                [self command:@[@"sub-remove", [NSString stringWithFormat:@"%lld", trackId]]];
            }
        }
    }
}

- (NSString *)tracksJsonForType:(NSString *)wantedType {
    if (!_mpv) return @"[]";
    NSMutableArray<NSDictionary *> *tracks = [NSMutableArray array];
    long long count = [self int64Property:"track-list/count" fallback:0];
    int logicalIndex = 0;

    for (long long index = 0; index < count; index++) {
        NSString *prefix = [NSString stringWithFormat:@"track-list/%lld", index];
        NSString *type = [self stringProperty:[[prefix stringByAppendingString:@"/type"] UTF8String] fallback:@""];
        if (![type isEqualToString:wantedType]) {
            continue;
        }

        long long trackId = [self int64Property:[[prefix stringByAppendingString:@"/id"] UTF8String] fallback:logicalIndex + 1];
        NSString *title = [self trackStringAtIndex:index field:@"title"];
        NSString *language = [self trackStringAtIndex:index field:@"lang"];
        NSString *codec = [self trackStringAtIndex:index field:@"codec"];
        NSString *decoderDescription = [self trackStringAtIndex:index field:@"decoder-desc"];
        NSString *channels = [self trackStringAtIndex:index field:@"demux-channels"];
        long long channelCount = [self int64Property:[[prefix stringByAppendingString:@"/demux-channel-count"] UTF8String] fallback:0];
        BOOL selected = [self flagProperty:[[prefix stringByAppendingString:@"/selected"] UTF8String] fallback:NO];
        BOOL forced = [self flagProperty:[[prefix stringByAppendingString:@"/forced"] UTF8String] fallback:NO];
        NSString *label = [self formatTrackTitleWithType:type
                                                   index:logicalIndex
                                                   title:title
                                                language:language
                                                   codec:codec
                                      decoderDescription:decoderDescription
                                                channels:channels
                                            channelCount:(int)channelCount];
        [tracks addObject:@{
            @"index": @(logicalIndex),
            @"id": [NSString stringWithFormat:@"%lld", trackId],
            @"label": label ?: @"",
            @"language": language ?: @"",
            @"codec": codec ?: @"",
            @"selected": @(selected),
            @"forced": @(forced),
        }];
        logicalIndex += 1;
    }

    NSData *data = [NSJSONSerialization dataWithJSONObject:tracks options:0 error:nil];
    if (!data) return @"[]";
    return [[NSString alloc] initWithData:data encoding:NSUTF8StringEncoding] ?: @"[]";
}

- (NSString *)trackStringAtIndex:(long long)index field:(NSString *)field {
    NSString *key = [NSString stringWithFormat:@"track-list/%lld/%@", index, field];
    return [[self stringProperty:key.UTF8String fallback:@""] stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
}

- (NSString *)formatTrackTitleWithType:(NSString *)type
                                 index:(int)index
                                 title:(NSString *)title
                              language:(NSString *)language
                                 codec:(NSString *)codec
                    decoderDescription:(NSString *)decoderDescription
                              channels:(NSString *)channels
                          channelCount:(int)channelCount {
    NSString *base = [self ifNotBlank:title]
        ?: [self localizedLanguageName:language]
        ?: ([type isEqualToString:@"sub"]
            ? [NSString stringWithFormat:@"Subtitle %d", index + 1]
            : [NSString stringWithFormat:@"Track %d", index + 1]);
    NSString *codecName = [type isEqualToString:@"sub"]
        ? nil
        : ([self codecDisplayName:codec] ?: [self codecDisplayName:decoderDescription]);
    NSString *channelName = [type isEqualToString:@"audio"]
        ? [self channelLayoutNameWithChannels:channels channelCount:channelCount]
        : nil;
    NSMutableArray<NSString *> *details = [NSMutableArray array];
    for (NSString *detail in @[channelName ?: @"", codecName ?: @""]) {
        if (detail.length == 0) continue;
        if ([base rangeOfString:detail options:NSCaseInsensitiveSearch].location == NSNotFound) {
            [details addObject:detail];
        }
    }
    return details.count == 0
        ? base
        : [NSString stringWithFormat:@"%@ (%@)", base, [details componentsJoinedByString:@", "]];
}

- (NSString *)ifNotBlank:(NSString *)value {
    NSString *trimmed = [(value ?: @"") stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
    return trimmed.length == 0 ? nil : trimmed;
}

- (NSString *)localizedLanguageName:(NSString *)languageCode {
    NSString *code = [self ifNotBlank:languageCode];
    if (!code) return nil;
    return [[NSLocale currentLocale] displayNameForKey:NSLocaleLanguageCode value:code] ?: code;
}

- (NSString *)channelLayoutNameWithChannels:(NSString *)channels channelCount:(int)channelCount {
    NSString *normalized = [self ifNotBlank:channels];
    if (normalized && ![normalized.lowercaseString hasPrefix:@"unknown"]) {
        NSString *lower = normalized.lowercaseString;
        if ([lower isEqualToString:@"mono"]) return @"Mono";
        if ([lower isEqualToString:@"stereo"]) return @"Stereo";
        return normalized;
    }
    switch (channelCount) {
        case 1: return @"Mono";
        case 2: return @"Stereo";
        case 6: return @"5.1";
        case 8: return @"7.1";
        default:
            return channelCount > 0 ? [NSString stringWithFormat:@"%dch", channelCount] : nil;
    }
}

- (NSString *)codecDisplayName:(NSString *)value {
    NSString *raw = [self ifNotBlank:value];
    if (!raw) return nil;
    NSString *codec = raw.lowercaseString;
    if ([codec containsString:@"eac3"] || [codec containsString:@"e-ac-3"] || [codec containsString:@"e ac-3"]) {
        return ([codec containsString:@"joc"] || [codec containsString:@"atmos"]) ? @"E-AC-3-JOC" : @"E-AC-3";
    }
    if ([codec containsString:@"truehd"] || [codec containsString:@"true hd"]) return @"TrueHD";
    if ([codec containsString:@"ac3"] || [codec containsString:@"ac-3"]) return @"AC-3";
    if ([codec containsString:@"dts-hd"] || [codec containsString:@"dtshd"] || [codec containsString:@"dts hd"]) return @"DTS-HD";
    if ([codec containsString:@"dts"] || [codec isEqualToString:@"dca"]) return @"DTS";
    if ([codec containsString:@"aac"]) return @"AAC";
    if ([codec containsString:@"mp3"] || [codec containsString:@"mpeg audio"]) return @"MP3";
    if ([codec containsString:@"mp2"]) return @"MP2";
    if ([codec containsString:@"opus"]) return @"Opus";
    if ([codec containsString:@"vorbis"]) return @"Vorbis";
    if ([codec containsString:@"flac"]) return @"FLAC";
    if ([codec containsString:@"alac"]) return @"ALAC";
    if ([codec containsString:@"pcm"] || [codec containsString:@"wav"]) return @"WAV";
    if ([codec containsString:@"amr_wb"] || [codec containsString:@"amr-wb"]) return @"AMR-WB";
    if ([codec containsString:@"amr_nb"] || [codec containsString:@"amr-nb"]) return @"AMR-NB";
    if ([codec containsString:@"amr"]) return @"AMR";
    if ([codec containsString:@"iamf"]) return @"IAMF";
    if ([codec containsString:@"mpegh"] || [codec containsString:@"mpeg-h"]) return @"MPEG-H";
    if ([codec containsString:@"pgs"] || [codec containsString:@"hdmv"]) return @"PGS";
    if ([codec containsString:@"subrip"] || [codec isEqualToString:@"srt"]) return @"SRT";
    if ([codec containsString:@"ass"] || [codec containsString:@"ssa"]) return @"SSA";
    if ([codec containsString:@"webvtt"] || [codec isEqualToString:@"vtt"]) return @"VTT";
    if ([codec containsString:@"ttml"]) return @"TTML";
    if ([codec containsString:@"mov_text"] || [codec containsString:@"tx3g"]) return @"TX3G";
    if ([codec containsString:@"dvb"]) return @"DVB";
    return raw;
}

- (void)handleScriptMessage:(NSDictionary *)message {
    NSString *type = message[@"type"];
    if (![type isKindOfClass:[NSString class]]) {
        return;
    }

    id rawValue = message[@"value"];
    NSNumber *value = [rawValue isKindOfClass:[NSNumber class]] ? rawValue : nil;
    if ([type isEqualToString:@"controlsReady"]) {
        _controlsWebReady = YES;
        [self flushPendingControlsJsonIfReady];
        [self syncControls];
        return;
    }
    if ([type isEqualToString:@"selectSubtitleTrack"] && value) {
        [self selectSubtitleTrackId:(int)llround(value.doubleValue)];
        [self syncControls];
        return;
    }
    if ([type isEqualToString:@"setPlaybackState"] || [type isEqualToString:@"setPlaybackStateQuiet"]) {
        BOOL shouldPlay = value && value.doubleValue >= 0.5;
        if (shouldPlay && [self isEnded]) {
            [self seekToMilliseconds:0];
        }
        [self setPaused:!shouldPlay];
        if (_eventSink && _eventMethod) {
            [self sendPlayerEvent:type value:shouldPlay ? 1.0 : 0.0];
        }
        return;
    }
    if ([type isEqualToString:@"toggleFullscreen"]) {
        [self beginFullscreenTransitionWithReason:@"control-toggle"];
    }
    if ([type isEqualToString:@"dragWindow"]) {
        [self beginWindowTrackingWithEdge:0];
        return;
    }
    if ([type isEqualToString:@"resizeWindow"] && value) {
        NSInteger edge = (NSInteger)llround(value.doubleValue);
        if (edge >= 10 && edge <= 17) {
            [self beginWindowTrackingWithEdge:edge];
        }
        return;
    }

    if (_eventSink && _eventMethod) {
        [self sendPlayerEvent:type value:value ? value.doubleValue : 0.0];
        return;
    }

    if ([type isEqualToString:@"toggle"]) {
        [self setPaused:![self isPaused]];
        [self syncControls];
    } else if ([type isEqualToString:@"seekPercent"]) {
        double duration = [self doubleProperty:"duration" fallback:0.0];
        if (duration > 0.0 && value) {
            [self seekToMilliseconds:(long long)llround(duration * value.doubleValue * 1000.0)];
        }
    } else if ([type isEqualToString:@"scrubFinish"] && value) {
        [self seekToMilliseconds:(long long)llround(value.doubleValue)];
    }
}

- (NSEvent *)handlePlayerKeyEvent:(NSEvent *)event {
    if (event.type == NSEventTypeKeyDown && _controlsWebReady && event.window &&
        event.window == _webView.window && event.window.firstResponder == _webView) {
        NSString *characters = event.charactersIgnoringModifiers;
        unichar key = characters.length == 1 ? [characters characterAtIndex:0] : 0;
        if (key >= NSUpArrowFunctionKey && key <= NSRightArrowFunctionKey) {
            [_webView keyDown:event];
            return nil;
        }
    }
    if (event.type != NSEventTypeSystemDefined || event.subtype != NX_SUBTYPE_AUX_CONTROL_BUTTONS) {
        return event;
    }

    NSInteger data = event.data1;
    int keyCode = (int)((data & 0xFFFF0000) >> 16);
    NSString *eventType = nil;
    switch (keyCode) {
        case NX_KEYTYPE_PLAY:
            eventType = @"keyboardToggle";
            break;
        case NX_KEYTYPE_NEXT:
        case NX_KEYTYPE_FAST:
            eventType = @"keyboardSeekForward";
            break;
        case NX_KEYTYPE_PREVIOUS:
        case NX_KEYTYPE_REWIND:
            eventType = @"keyboardSeekBack";
            break;
        default:
            break;
    }
    if (!eventType) {
        return event;
    }

    NSWindow *hostWindow = _hostView.window;
    if (!NSApp.isActive || (hostWindow && NSApp.keyWindow && NSApp.keyWindow != hostWindow)) {
        return event;
    }

    int keyFlags = (int)(data & 0x0000FFFF);
    int keyState = (keyFlags & 0x0000FF00) >> 8;
    BOOL isKeyDown = keyState == 0x0A;
    BOOL isRepeat = (keyFlags & 0x1) != 0;
    if (isKeyDown && !isRepeat && !_remoteCommandsActive) {
        [self dispatchMediaKeyPlayerEvent:eventType];
    }
    return nil;
}

// Registers with the system's now-playing infrastructure so macOS (rcd) routes
// hardware media keys here instead of launching the default media app (Music).
// While registration is active, the local NSSystemDefined monitor only swallows
// the raw key events; playback commands arrive through these handlers.
- (void)activateRemoteCommands {
    if (_remoteCommandsActive) {
        return;
    }
    _remoteCommandsActive = YES;
    __weak MpvWebPlayer *weakSelf = self;
    MPRemoteCommandCenter *center = [MPRemoteCommandCenter sharedCommandCenter];
    [center.togglePlayPauseCommand addTargetWithHandler:^MPRemoteCommandHandlerStatus(MPRemoteCommandEvent *event) {
        [weakSelf dispatchMediaKeyPlayerEvent:@"keyboardToggle"];
        return MPRemoteCommandHandlerStatusSuccess;
    }];
    [center.playCommand addTargetWithHandler:^MPRemoteCommandHandlerStatus(MPRemoteCommandEvent *event) {
        MpvWebPlayer *strongSelf = weakSelf;
        if (strongSelf && strongSelf->_cachedPaused.load()) {
            [strongSelf dispatchMediaKeyPlayerEvent:@"keyboardToggle"];
        }
        return MPRemoteCommandHandlerStatusSuccess;
    }];
    [center.pauseCommand addTargetWithHandler:^MPRemoteCommandHandlerStatus(MPRemoteCommandEvent *event) {
        MpvWebPlayer *strongSelf = weakSelf;
        if (strongSelf && !strongSelf->_cachedPaused.load()) {
            [strongSelf dispatchMediaKeyPlayerEvent:@"keyboardToggle"];
        }
        return MPRemoteCommandHandlerStatusSuccess;
    }];
    [center.nextTrackCommand addTargetWithHandler:^MPRemoteCommandHandlerStatus(MPRemoteCommandEvent *event) {
        [weakSelf dispatchMediaKeyPlayerEvent:@"keyboardSeekForward"];
        return MPRemoteCommandHandlerStatusSuccess;
    }];
    [center.previousTrackCommand addTargetWithHandler:^MPRemoteCommandHandlerStatus(MPRemoteCommandEvent *event) {
        [weakSelf dispatchMediaKeyPlayerEvent:@"keyboardSeekBack"];
        return MPRemoteCommandHandlerStatusSuccess;
    }];
    MPNowPlayingInfoCenter *info = [MPNowPlayingInfoCenter defaultCenter];
    info.playbackState = MPNowPlayingPlaybackStatePlaying;
}

- (void)deactivateRemoteCommands {
    if (!_remoteCommandsActive) {
        return;
    }
    _remoteCommandsActive = NO;
    MPRemoteCommandCenter *center = [MPRemoteCommandCenter sharedCommandCenter];
    [center.togglePlayPauseCommand removeTarget:nil];
    [center.playCommand removeTarget:nil];
    [center.pauseCommand removeTarget:nil];
    [center.nextTrackCommand removeTarget:nil];
    [center.previousTrackCommand removeTarget:nil];
    MPNowPlayingInfoCenter *info = [MPNowPlayingInfoCenter defaultCenter];
    info.playbackState = MPNowPlayingPlaybackStateStopped;
    info.nowPlayingInfo = nil;
    _lastNowPlayingTitle = nil;
    [_nowPlayingArtworkTask cancel];
    _nowPlayingArtworkTask = nil;
    _nowPlayingArtwork = nil;
    _nowPlayingArtworkUrl = nil;
    _nowPlayingTitleOverride = nil;
    _nowPlayingSubtitle = nil;
}

- (void)setNowPlayingArtworkUrlString:(NSString *)urlString {
    NSString *cleaned = urlString ?: @"";
    if ([cleaned isEqualToString:_nowPlayingArtworkUrl ?: @""]) {
        return;
    }
    _nowPlayingArtworkUrl = cleaned;
    [_nowPlayingArtworkTask cancel];
    _nowPlayingArtworkTask = nil;
    _nowPlayingArtwork = nil;
    NSURL *url = (cleaned.length > 0) ? [NSURL URLWithString:cleaned] : nil;
    if (!url) {
        [self pushNowPlayingArtwork];
        return;
    }
    __weak MpvWebPlayer *weakSelf = self;
    _nowPlayingArtworkTask = [[NSURLSession sharedSession] dataTaskWithURL:url
                                                         completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
        if (error || !data) {
            return;
        }
        NSImage *image = [[NSImage alloc] initWithData:data];
        if (!image) {
            return;
        }
        MPMediaItemArtwork *artwork = [[MPMediaItemArtwork alloc] initWithBoundsSize:image.size
                                                                      requestHandler:^NSImage *(CGSize size) {
            return image;
        }];
        dispatch_async(dispatch_get_main_queue(), ^{
            MpvWebPlayer *strongSelf = weakSelf;
            if (!strongSelf || ![cleaned isEqualToString:strongSelf->_nowPlayingArtworkUrl ?: @""]) {
                return;
            }
            strongSelf->_nowPlayingArtwork = artwork;
            strongSelf->_nowPlayingArtworkTask = nil;
            [strongSelf pushNowPlayingArtwork];
        });
    }];
    [_nowPlayingArtworkTask resume];
}

// Title/subtitle come from the app's own metadata (show name, "S1E4 - Episode")
// rather than mpv's media-title, which for streams is just the file name.
- (void)setNowPlayingTitle:(NSString *)title subtitle:(NSString *)subtitle artworkUrl:(NSString *)artworkUrl {
    NSString *cleanTitle = title ?: @"";
    NSString *cleanSubtitle = subtitle ?: @"";
    if (![cleanTitle isEqualToString:_nowPlayingTitleOverride ?: @""]
        || ![cleanSubtitle isEqualToString:_nowPlayingSubtitle ?: @""]) {
        _nowPlayingTitleOverride = cleanTitle;
        _nowPlayingSubtitle = cleanSubtitle;
        _nowPlayingMetadataDirty = YES;
    }
    [self setNowPlayingArtworkUrlString:artworkUrl];
}

// Merges the artwork into whatever now-playing info is currently published,
// without waiting for the next periodic update.
- (void)pushNowPlayingArtwork {
    if (!_remoteCommandsActive) {
        return;
    }
    MPNowPlayingInfoCenter *info = [MPNowPlayingInfoCenter defaultCenter];
    NSMutableDictionary *nowPlaying = [info.nowPlayingInfo mutableCopy] ?: [NSMutableDictionary dictionary];
    if (_nowPlayingArtwork) {
        nowPlaying[MPMediaItemPropertyArtwork] = _nowPlayingArtwork;
    } else {
        [nowPlaying removeObjectForKey:MPMediaItemPropertyArtwork];
    }
    info.nowPlayingInfo = nowPlaying;
}

- (void)updateNowPlayingWithTitle:(NSString *)title
                         duration:(double)duration
                         position:(double)position
                           paused:(BOOL)paused
                            speed:(double)speed {
    if (!_remoteCommandsActive) {
        return;
    }
    // The system extrapolates elapsed time from rate, so only push an update on
    // a real change (state, title, duration, speed, or a seek).
    NSTimeInterval now = NSDate.timeIntervalSinceReferenceDate;
    double expectedPosition = _lastNowPlayingPosition
        + (_lastNowPlayingPaused ? 0.0 : (now - _lastNowPlayingPushedAt) * _lastNowPlayingSpeed);
    BOOL seeked = fabs(position - expectedPosition) > 3.0;
    NSString *displayTitle = (_nowPlayingTitleOverride.length > 0) ? _nowPlayingTitleOverride : title;
    BOOL changed = _nowPlayingMetadataDirty
        || paused != _lastNowPlayingPaused
        || fabs(duration - _lastNowPlayingDuration) > 0.5
        || fabs(speed - _lastNowPlayingSpeed) > 0.01
        || seeked
        || (displayTitle && ![displayTitle isEqualToString:_lastNowPlayingTitle ?: @""]);
    if (!changed) {
        return;
    }
    _nowPlayingMetadataDirty = NO;
    _lastNowPlayingPaused = paused;
    _lastNowPlayingDuration = duration;
    _lastNowPlayingPosition = position;
    _lastNowPlayingSpeed = speed;
    _lastNowPlayingTitle = displayTitle;
    _lastNowPlayingPushedAt = now;
    NSMutableDictionary *nowPlaying = [NSMutableDictionary dictionary];
    nowPlaying[MPNowPlayingInfoPropertyMediaType] = @(MPNowPlayingInfoMediaTypeVideo);
    nowPlaying[MPMediaItemPropertyTitle] = (displayTitle.length > 0) ? displayTitle : @"Nuvio";
    if (_nowPlayingSubtitle.length > 0) {
        nowPlaying[MPMediaItemPropertyArtist] = _nowPlayingSubtitle;
    }
    if (duration > 0.0) {
        nowPlaying[MPMediaItemPropertyPlaybackDuration] = @(duration);
    }
    nowPlaying[MPNowPlayingInfoPropertyElapsedPlaybackTime] = @(position);
    nowPlaying[MPNowPlayingInfoPropertyPlaybackRate] = @(paused ? 0.0 : speed);
    if (_nowPlayingArtwork) {
        nowPlaying[MPMediaItemPropertyArtwork] = _nowPlayingArtwork;
    }
    MPNowPlayingInfoCenter *info = [MPNowPlayingInfoCenter defaultCenter];
    info.nowPlayingInfo = nowPlaying;
    info.playbackState = paused ? MPNowPlayingPlaybackStatePaused : MPNowPlayingPlaybackStatePlaying;
}

- (void)dispatchMediaKeyPlayerEvent:(NSString *)type {
    if (_eventSink && _eventMethod) {
        [self sendPlayerEvent:type value:0.0];
        return;
    }

    if ([type isEqualToString:@"keyboardToggle"]) {
        [self setPaused:![self isPaused]];
        [self syncControls];
    } else if ([type isEqualToString:@"keyboardSeekForward"]) {
        [self seekByMilliseconds:10 * 1000];
        [self syncControls];
    } else if ([type isEqualToString:@"keyboardSeekBack"]) {
        [self seekByMilliseconds:-10 * 1000];
        [self syncControls];
    }
}

@end

static void runOnMainSync(dispatch_block_t block) {
    if ([NSThread isMainThread]) {
        block();
    } else {
        dispatch_sync(dispatch_get_main_queue(), block);
    }
}

static void runOnMainAsync(dispatch_block_t block) {
    if ([NSThread isMainThread]) {
        block();
    } else {
        dispatch_async(dispatch_get_main_queue(), block);
    }
}

static void throwJavaError(JNIEnv *env, NSString *message) {
    jclass exceptionClass = env->FindClass("java/lang/IllegalStateException");
    if (exceptionClass) {
        env->ThrowNew(exceptionClass, message.UTF8String);
    }
}

static std::string jstringToString(JNIEnv *env, jstring value) {
    if (!value) return std::string();
    jsize length = env->GetStringLength(value);
    const jchar *chars = env->GetStringChars(value, nullptr);
    if (!chars) {
        return std::string();
    }
    NSString *string = [NSString stringWithCharacters:(const unichar *)chars length:(NSUInteger)length];
    env->ReleaseStringChars(value, chars);

    NSData *data = [string dataUsingEncoding:NSUTF8StringEncoding];
    if (!data) {
        return std::string();
    }
    std::string result((const char *)data.bytes, data.length);
    return result;
}

static NSArray<NSString *> *jstringArrayToNSArray(JNIEnv *env, jobjectArray values) {
    NSMutableArray<NSString *> *result = [NSMutableArray array];
    if (!values) {
        return result;
    }
    jsize count = env->GetArrayLength(values);
    for (jsize index = 0; index < count; index++) {
        jstring item = (jstring)env->GetObjectArrayElement(values, index);
        std::string value = jstringToString(env, item);
        if (!value.empty()) {
            [result addObject:[NSString stringWithUTF8String:value.c_str()]];
        }
        env->DeleteLocalRef(item);
    }
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setMacosWindowFullscreen(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong windowViewPtr,
    jboolean fullscreen
) {
    NSView *windowView = (__bridge NSView *)(void *)(intptr_t)windowViewPtr;
    if (!windowView) return;
    BOOL requestedFullscreen = fullscreen == JNI_TRUE;
    runOnMainAsync(^{
        NSWindow *window = windowView.window;
        if (!window) return;
        BOOL isFullscreen = (window.styleMask & NSWindowStyleMaskFullScreen) != 0;
        if (isFullscreen != requestedFullscreen) {
            [window toggleFullScreen:nil];
        }
    });
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_macosVideoApplications(JNIEnv *env, jobject) {
    @autoreleasepool {
        NSMutableOrderedSet<NSURL *> *urls = [NSMutableOrderedSet orderedSet];
        for (NSString *extension in @[@"mp4", @"mkv", @"avi"]) {
            UTType *type = [UTType typeWithFilenameExtension:extension];
            if (type) [urls addObjectsFromArray:[NSWorkspace.sharedWorkspace URLsForApplicationsToOpenContentType:type]];
        }
        NSMutableArray<NSString *> *paths = [NSMutableArray array];
        for (NSURL *url in urls) {
            NSBundle *bundle = [NSBundle bundleWithURL:url];
            NSString *category = bundle.infoDictionary[@"LSApplicationCategoryType"];
            if (category.length && ![category isEqualToString:@"public.app-category.video"]) continue;
            if (![NSFileManager.defaultManager isExecutableFileAtPath:bundle.executablePath]) continue;
            for (NSDictionary *type in bundle.infoDictionary[@"CFBundleDocumentTypes"]) {
                if ([type[@"CFBundleTypeRole"] isEqualToString:@"Viewer"]) {
                    [paths addObject:url.path];
                    break;
                }
            }
        }
        jobjectArray result = env->NewObjectArray((jsize)paths.count, env->FindClass("java/lang/String"), nullptr);
        for (NSUInteger i = 0; i < paths.count; ++i) {
            jstring path = javaStringFromNSString(env, paths[i]);
            env->SetObjectArrayElement(result, (jsize)i, path);
            env->DeleteLocalRef(path);
        }
        return result;
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_create(
    JNIEnv *env,
    jobject /* bridge */,
    jlong hostViewPtr,
    jstring sourceUrl,
    jobjectArray headerLines,
    jstring lavfOptions,
    jboolean playWhenReady,
    jlong initialPositionMs,
    jfloat initialProgressFraction,
    jstring controlsPageUrl,
    jint decoderPriority,
    jboolean nvidiaRtxSuperResolutionEnabled,
    jboolean /*nvidiaRtxHdrEnabled*/,
    jobject eventSink
) {
    NSView *hostView = (__bridge NSView *)(void *)(intptr_t)hostViewPtr;
    if (!hostView) {
        throwJavaError(env, @"Unable to resolve the AWT host NSView for native playback.");
        return 0;
    }

    JavaVM *javaVm = nullptr;
    env->GetJavaVM(&javaVm);
    jobject eventSinkRef = nullptr;
    jmethodID eventMethod = nullptr;
    jmethodID logMethod = nullptr;
    if (eventSink) {
        eventSinkRef = env->NewGlobalRef(eventSink);
        jclass eventSinkClass = env->GetObjectClass(eventSink);
        eventMethod = env->GetMethodID(eventSinkClass, "onPlayerEvent", "(Ljava/lang/String;D)V");
        logMethod = env->GetMethodID(eventSinkClass, "onPlayerLog", "(Ljava/lang/String;ILjava/lang/String;)V");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            logMethod = nullptr;
        }
        env->DeleteLocalRef(eventSinkClass);
        if (!eventMethod) {
            if (eventSinkRef) {
                env->DeleteGlobalRef(eventSinkRef);
            }
            throwJavaError(env, @"Native player event sink is missing onPlayerEvent(String, Double).");
            return 0;
        }
    }

    std::string source = jstringToString(env, sourceUrl);
    std::string controls = jstringToString(env, controlsPageUrl);
    NSArray<NSString *> *headers = jstringArrayToNSArray(env, headerLines);
    std::string lavf = jstringToString(env, lavfOptions);
    __block MpvWebPlayer *player = nil;
    __block NSString *error = nil;
    runOnMainSync(^{
        @try {
            player = [[MpvWebPlayer alloc]
                initWithHostView:hostView
                    sourceUrl:[NSString stringWithUTF8String:source.c_str()]
                    headerLines:headers
                     lavfOptions:[NSString stringWithUTF8String:lavf.c_str()]
                   playWhenReady:playWhenReady == JNI_TRUE
                initialPositionMs:initialPositionMs
          initialProgressFraction:initialProgressFraction
                     controlsUrl:[NSString stringWithUTF8String:controls.c_str()]
                 decoderPriority:decoderPriority
                          javaVm:javaVm
                       eventSink:eventSinkRef
                     eventMethod:eventMethod
                       logMethod:logMethod];
        } @catch (NSException *exception) {
            error = exception.reason ?: exception.name;
        }
    });

    if (error) {
        if (eventSinkRef) {
            env->DeleteGlobalRef(eventSinkRef);
        }
        throwJavaError(env, error);
        return 0;
    }

    return (jlong)(intptr_t)CFBridgingRetain(player);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_dispose(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge_transfer MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainSync(^{
        [player shutdown];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_updateControls(
    JNIEnv *env,
    jobject /* bridge */,
    jlong handle,
    jstring controlsJson
) {
    if (handle == 0) return;
    std::string controls = jstringToString(env, controlsJson);
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player updateControlsJson:[NSString stringWithUTF8String:controls.c_str()]];
    });
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_createThumbnailer(
    JNIEnv *env,
    jobject /* bridge */,
    jstring sourceUrl,
    jobjectArray headerLines,
    jstring lavfOptions,
    jint /* decoderPriority */
) {
    std::string source = jstringToString(env, sourceUrl);
    if (source.empty()) return 0;
    std::string lavf = jstringToString(env, lavfOptions);
    std::vector<std::string> headers;
    if (headerLines) {
        jsize count = env->GetArrayLength(headerLines);
        headers.reserve((size_t)count);
        for (jsize index = 0; index < count; index++) {
            jstring line = (jstring)env->GetObjectArrayElement(headerLines, index);
            std::string value = jstringToString(env, line);
            if (!value.empty()) headers.push_back(value);
            if (line) env->DeleteLocalRef(line);
        }
    }
    SeekThumbnailer *thumbnailer = seekThumbnailerCreate(source, headers, lavf);
    return (jlong)(intptr_t)thumbnailer;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_grabThumbnail(
    JNIEnv *env,
    jobject /* bridge */,
    jlong handle,
    jlong positionMs,
    jint width,
    jint height,
    jboolean exact
) {
    if (handle == 0) return nullptr;
    auto *thumbnailer = (SeekThumbnailer *)(intptr_t)handle;
    if (!seekThumbnailerGrab(thumbnailer, positionMs, width, height, exact == JNI_TRUE)) {
        return nullptr;
    }
    jsize size = (jsize)thumbnailer->pixels.size();
    jbyteArray result = env->NewByteArray(size);
    if (result && size > 0) {
        env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte *>(thumbnailer->pixels.data()));
    }
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_disposeThumbnailer(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return;
    auto *thumbnailer = (SeekThumbnailer *)(intptr_t)handle;
    seekThumbnailerDispose(thumbnailer);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_sendSeekPreview(
    JNIEnv *env,
    jobject /* bridge */,
    jlong handle,
    jstring payloadJson
) {
    if (handle == 0 || !payloadJson) return;
    std::string payload = jstringToString(env, payloadJson);
    if (payload.empty()) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player sendSeekPreviewJson:[NSString stringWithUTF8String:payload.c_str()]];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setNowPlayingMetadata(
    JNIEnv *env,
    jobject /* bridge */,
    jlong handle,
    jstring title,
    jstring subtitle,
    jstring artworkUrl
) {
    if (handle == 0) return;
    std::string titleText = jstringToString(env, title);
    std::string subtitleText = jstringToString(env, subtitle);
    std::string url = jstringToString(env, artworkUrl);
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player setNowPlayingTitle:[NSString stringWithUTF8String:titleText.c_str()]
                          subtitle:[NSString stringWithUTF8String:subtitleText.c_str()]
                        artworkUrl:[NSString stringWithUTF8String:url.c_str()]];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_requestFocus(
    JNIEnv *,
    jobject,
    jlong handle
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player requestFocus];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_beginWindowDrag(
    JNIEnv *, jobject, jlong handle
) {
    if (handle == 0) return;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setWindowResizable(
    JNIEnv *, jobject, jlong, jboolean
) {
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setWindowAspectRatio(
    JNIEnv *, jobject, jlong windowViewPtr, jfloat ratio
) {
    if (windowViewPtr == 0 || !(ratio > 0.0f)) return;
    NSView *view = (__bridge NSView *)(void *)(intptr_t)windowViewPtr;
    runOnMainAsync(^{
        view.window.contentAspectRatio = NSMakeSize(ratio, 1.0);
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_layoutNativeSubviews(
    JNIEnv *, jobject, jlong
) {
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_reparentSurfaceNative(
    JNIEnv *, jobject, jlong handle, jlong hostViewPtr
) {
    if (handle == 0 || hostViewPtr == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    NSView *hostView = (__bridge NSView *)(void *)(intptr_t)hostViewPtr;
    // AWT can query Java focus while the PiP window becomes key. Its main thread
    // then waits in AWTRunLoopMode for the EDT, which is waiting here. GCD's main
    // queue is not serviced in that mode; schedule the move in AWT's loop too.
    // Keep the move synchronous so the old window is not disposed before it ends.
    [player performSelectorOnMainThread:@selector(reparentSurfaceToHostView:)
                            withObject:hostView
                         waitUntilDone:YES
                                 modes:@[NSRunLoopCommonModes, @"AWTRunLoopMode"]];
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setPaused(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jboolean paused
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player setPaused:paused == JNI_TRUE];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_seekTo(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jlong positionMs
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player seekToMilliseconds:positionMs];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_seekBy(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jlong offsetMs
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player seekByMilliseconds:offsetMs];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSpeed(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jfloat speed
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player setSpeed:speed];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_adjustVolume(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jfloat delta
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player adjustVolume:delta];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setVolume(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jfloat level
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player setVolume:level];
    });
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_durationMs(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return 0;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    return [player durationMs];
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_positionMs(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return 0;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    return [player positionMs];
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_bufferedPositionMs(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return 0;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    return [player bufferedPositionMs];
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_isLoading(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return JNI_TRUE;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    return [player isLoading] ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_isEnded(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return JNI_FALSE;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    return [player isEnded] ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_isPaused(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return JNI_TRUE;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    return [player isPaused] ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_speed(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return 1.0f;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    return (jfloat)[player speed];
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_volume(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return 1.0f;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    return (jfloat)[player volume];
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setResizeMode(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jint mode
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player setResizeMode:(int)mode];
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_audioTracksJson(
    JNIEnv *env,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return env->NewStringUTF("[]");
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    NSString *json = [player audioTracksJson] ?: @"[]";
    return env->NewStringUTF(json.UTF8String);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_stringProperty(
    JNIEnv *env,
    jobject /* bridge */,
    jlong handle,
    jstring name
) {
    if (handle == 0 || name == nullptr) return env->NewStringUTF("");
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    const char *chars = env->GetStringUTFChars(name, nullptr);
    NSString *value = [player stringProperty:chars fallback:@""];
    env->ReleaseStringUTFChars(name, chars);
    return env->NewStringUTF(value.UTF8String);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_subtitleTracksJson(
    JNIEnv *env,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return env->NewStringUTF("[]");
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    NSString *json = [player subtitleTracksJson] ?: @"[]";
    return env->NewStringUTF(json.UTF8String);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_selectAudioTrack(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jint trackId
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player selectAudioTrackId:(int)trackId];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setAudioLanguages(
    JNIEnv *env,
    jobject /* bridge */,
    jlong handle,
    jstring languages
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    NSString *value = [NSString stringWithUTF8String:jstringToString(env, languages).c_str()] ?: @"";
    runOnMainAsync(^{
        [player setAudioLanguages:value];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_selectSubtitleTrack(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jint trackId
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player selectSubtitleTrackId:(int)trackId];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_addSubtitleUrl(
    JNIEnv *env,
    jobject /* bridge */,
    jlong handle,
    jstring url
) {
    if (handle == 0) return;
    std::string subtitleUrl = jstringToString(env, url);
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player addSubtitleUrl:[NSString stringWithUTF8String:subtitleUrl.c_str()]];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_clearExternalSubtitles(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player removeExternalSubtitles];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_clearExternalSubtitlesAndSelect(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jint trackId
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player removeExternalSubtitlesAndSelect:(int)trackId];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSubtitleVisible(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jboolean visible
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player setSubtitleVisible:visible == JNI_TRUE];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSubtitleDelayMs(
    JNIEnv * /* env */,
    jobject /* bridge */,
    jlong handle,
    jint delayMs
) {
    if (handle == 0) return;
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player setSubtitleDelayMs:(int)delayMs];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_applySubtitleStyle(
    JNIEnv *env,
    jobject /* bridge */,
    jlong handle,
    jstring textColor,
    jstring backgroundColor,
    jstring outlineColor,
    jfloat outlineSize,
    jboolean bold,
    jfloat fontSize,
    jint subPos,
    jboolean useLibass,
    jboolean stripSdh
) {
    if (handle == 0) return;
    std::string text = jstringToString(env, textColor);
    std::string background = jstringToString(env, backgroundColor);
    std::string outline = jstringToString(env, outlineColor);
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player applySubtitleStyleWithTextColor:[NSString stringWithUTF8String:text.c_str()]
                                backgroundColor:[NSString stringWithUTF8String:background.c_str()]
                                    outlineColor:[NSString stringWithUTF8String:outline.c_str()]
                                     outlineSize:(double)outlineSize
                                            bold:bold == JNI_TRUE
                                        fontSize:(double)fontSize
                                          subPos:(int)subPos
                                       useLibass:useLibass == JNI_TRUE
                                        stripSdh:stripSdh == JNI_TRUE];
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSubtitleAppearance(
    JNIEnv *env,
    jobject /* bridge */,
    jlong handle,
    jstring font,
    jstring fontsDir,
    jstring shadowColor,
    jfloat shadowOffset,
    jfloat shadowBlur
) {
    if (handle == 0) return;
    std::string fontName = jstringToString(env, font);
    std::string dir = jstringToString(env, fontsDir);
    std::string shadow = jstringToString(env, shadowColor);
    MpvWebPlayer *player = (__bridge MpvWebPlayer *)(void *)(intptr_t)handle;
    runOnMainAsync(^{
        [player applySubtitleAppearanceWithFont:[NSString stringWithUTF8String:fontName.c_str()]
                                       fontsDir:[NSString stringWithUTF8String:dir.c_str()]
                                    shadowColor:[NSString stringWithUTF8String:shadow.c_str()]
                                   shadowOffset:(double)shadowOffset
                                     shadowBlur:(double)shadowBlur];
    });
}
