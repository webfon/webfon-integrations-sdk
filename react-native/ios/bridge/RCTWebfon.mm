#import <WebfonSpec/WebfonSpec.h>

NS_ASSUME_NONNULL_BEGIN

/// WebfonBridge.swift's, by hand: Swift Package Manager builds Swift and Objective-C++ apart, with no generated header between them.
@interface WebfonBridge : NSObject
@property (nonatomic, copy, nullable) void (^onToken)(NSInteger id, NSString *jkt);
@property (nonatomic, copy, nullable) void (^onWidget)(NSString *name, NSString *_Nullable payload);
- (void)start:(NSString *)providerId domain:(NSString *)domain login:(BOOL)login;
- (void)token:(NSInteger)id token:(nullable NSString *)token failed:(BOOL)failed;
- (void)setScreen:(NSString *)title url:(nullable NSString *)url;
- (void)open;
- (void)logout;
- (void)invalidate;
@end

NS_ASSUME_NONNULL_END

/// src/NativeWebfon.ts on iOS.
@interface RCTWebfon : NativeWebfonSpecBase <NativeWebfonSpec>
@end

@implementation RCTWebfon {
  WebfonBridge *_webfon;
}

+ (NSString *)moduleName {
  return @"Webfon";
}

- (instancetype)init {
  if (self = [super init]) {
    _webfon = [WebfonBridge new];
    __weak RCTWebfon *module = self;
    _webfon.onToken = ^(NSInteger id, NSString *jkt) {
      [module emitOnToken:@{@"id" : @(id), @"jkt" : jkt}];
    };
    _webfon.onWidget = ^(NSString *name, NSString *payload) {
      [module emitOnWidget:@{@"name" : name, @"payload" : payload ?: (id)kCFNull}];
    };
  }
  return self;
}

/// The SDK's thread.
- (dispatch_queue_t)methodQueue {
  return dispatch_get_main_queue();
}

- (void)start:(NSString *)providerId domain:(NSString *)domain login:(BOOL)login {
  [_webfon start:providerId domain:domain login:login];
}

- (void)token:(double)id token:(NSString *)token failed:(BOOL)failed {
  [_webfon token:(NSInteger)id token:token failed:failed];
}

- (void)setScreen:(NSString *)title url:(NSString *)url {
  [_webfon setScreen:title url:url];
}

- (void)open {
  [_webfon open];
}

- (void)logout {
  [_webfon logout];
}

- (void)invalidate {
  [_webfon invalidate];
}

- (std::shared_ptr<facebook::react::TurboModule>)getTurboModule:(const facebook::react::ObjCTurboModule::InitParams &)params {
  return std::make_shared<facebook::react::NativeWebfonSpecJSI>(params);
}

@end
