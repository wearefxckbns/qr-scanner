#import <React/RCTBridgeModule.h>

@interface RCT_EXTERN_MODULE(QrCore, NSObject)

RCT_EXTERN_METHOD(parsePayload:(NSString *)input
                  resolver:(RCTPromiseResolveBlock)resolve
                  rejecter:(RCTPromiseRejectBlock)reject)

RCT_EXTERN_METHOD(scanImage:(NSString *)uriString
                  resolver:(RCTPromiseResolveBlock)resolve
                  rejecter:(RCTPromiseRejectBlock)reject)

@end
