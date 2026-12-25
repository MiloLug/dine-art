// SPDX-License-Identifier: MIT

#import <CoreFoundation/CoreFoundation.h>
#import <Security/Security.h>

#include <jni.h>
#include <stdio.h>
#include <stdlib.h>

static void reject(JNIEnv* env, const char* message) {
    if ((*env)->ExceptionCheck(env)) return;
    jclass exception = (*env)->FindClass(env, "java/security/cert/CertificateException");
    if (exception != NULL) (*env)->ThrowNew(env, exception, message);
}

// The description is translated by iOS; the domain and the code are not. The host is the one the policy holds.
static void rejectWithError(JNIEnv* env, CFErrorRef error, SecPolicyRef policy) {
    if (error == NULL) {
        reject(env, "SecTrust rejected the chain and gave no error");
        return;
    }
    CFStringRef description = CFErrorCopyDescription(error);
    CFDictionaryRef properties = SecPolicyCopyProperties(policy);
    CFTypeRef host = properties != NULL ? CFDictionaryGetValue(properties, kSecPolicyName) : NULL;
    CFStringRef text = CFStringCreateWithFormat(
            NULL, NULL, CFSTR("SecTrust rejected the chain%@%@: %@ %ld: %@"),
            host != NULL ? CFSTR(" for host ") : CFSTR(""), host != NULL ? host : CFSTR(""),
            CFErrorGetDomain(error), (long)CFErrorGetCode(error),
            description != NULL ? description : CFSTR("no description"));
    if (properties != NULL) CFRelease(properties);
    if (description != NULL) CFRelease(description);
    if (text == NULL) {
        reject(env, "SecTrust rejected the chain");
        return;
    }
    // As a Java string: ThrowNew takes modified UTF-8, which CFString doesn't make.
    CFIndex length = CFStringGetLength(text);
    UniChar* units = malloc((size_t)length * sizeof(UniChar) + 1);
    jstring message = NULL;
    if (units != NULL) {
        CFStringGetCharacters(text, CFRangeMake(0, length), units);
        message = (*env)->NewString(env, units, (jsize)length);
        free(units);
    }
    CFRelease(text);
    jclass exception = message != NULL
            ? (*env)->FindClass(env, "java/security/cert/CertificateException") : NULL;
    jmethodID constructor = exception != NULL
            ? (*env)->GetMethodID(env, exception, "<init>", "(Ljava/lang/String;)V") : NULL;
    jobject thrown = constructor != NULL
            ? (*env)->NewObject(env, exception, constructor, message) : NULL;
    if (thrown != NULL) (*env)->Throw(env, thrown);
    reject(env, "SecTrust rejected the chain");
}

// NULL with nothing thrown when Security has no certificate in the bytes.
static SecCertificateRef copyCertificate(JNIEnv* env, jbyteArray der) {
    jsize length = (*env)->GetArrayLength(env, der);
    CFMutableDataRef data = CFDataCreateMutable(NULL, length);
    if (data == NULL) return NULL;
    CFDataSetLength(data, length);
    SecCertificateRef certificate = NULL;
    if (CFDataGetLength(data) == length) {
        (*env)->GetByteArrayRegion(env, der, 0, length, (jbyte*)CFDataGetMutableBytePtr(data));
        if (!(*env)->ExceptionCheck(env)) certificate = SecCertificateCreateWithData(NULL, data);
    }
    CFRelease(data);
    return certificate;
}

static CFArrayRef copyCertificates(JNIEnv* env, jobjectArray chain) {
    jsize count = (*env)->GetArrayLength(env, chain);
    if (count == 0) return NULL;
    CFMutableArrayRef certificates = CFArrayCreateMutable(NULL, count, &kCFTypeArrayCallBacks);
    if (certificates == NULL) return NULL;
    for (jsize i = 0; i < count; i++) {
        jbyteArray der = (*env)->GetObjectArrayElement(env, chain, i);
        SecCertificateRef certificate = der != NULL ? copyCertificate(env, der) : NULL;
        if (certificate == NULL) {
            CFRelease(certificates);
            return NULL;
        }
        CFArrayAppendValue(certificates, certificate);
        CFRelease(certificate);
        (*env)->DeleteLocalRef(env, der);
    }
    if (CFArrayGetCount(certificates) != count) {
        CFRelease(certificates);
        return NULL;
    }
    return certificates;
}

static SecPolicyRef copyPolicy(JNIEnv* env, jstring host, jboolean server) {
    if (host == NULL) return SecPolicyCreateSSL(server == JNI_TRUE, NULL);
    const jchar* units = (*env)->GetStringChars(env, host, NULL);
    if (units == NULL) return NULL;
    CFStringRef name = CFStringCreateWithCharacters(NULL, units, (*env)->GetStringLength(env, host));
    (*env)->ReleaseStringChars(env, host, units);
    // A policy without a name would skip the host check.
    if (name == NULL) return NULL;
    SecPolicyRef policy = SecPolicyCreateSSL(server == JNI_TRUE, name);
    CFRelease(name);
    return policy;
}

static jobjectArray toJava(JNIEnv* env, CFArrayRef certificates) {
    CFIndex count = CFArrayGetCount(certificates);
    jclass bytes = (*env)->FindClass(env, "[B");
    if (bytes == NULL) return NULL;
    jobjectArray chain = (*env)->NewObjectArray(env, (jsize)count, bytes, NULL);
    if (chain == NULL) return NULL;
    for (CFIndex i = 0; i < count; i++) {
        SecCertificateRef certificate = (SecCertificateRef)CFArrayGetValueAtIndex(certificates, i);
        CFDataRef data = SecCertificateCopyData(certificate);
        if (data == NULL) return NULL;
        jsize length = (jsize)CFDataGetLength(data);
        jbyteArray der = (*env)->NewByteArray(env, length);
        if (der != NULL) {
            (*env)->SetByteArrayRegion(env, der, 0, length, (const jbyte*)CFDataGetBytePtr(data));
            (*env)->SetObjectArrayElement(env, chain, (jsize)i, der);
            (*env)->DeleteLocalRef(env, der);
        }
        CFRelease(data);
        if (der == NULL || (*env)->ExceptionCheck(env)) return NULL;
    }
    return chain;
}

static jobjectArray evaluate(JNIEnv* env, CFArrayRef certificates, SecPolicyRef policy) {
    SecTrustRef trust = NULL;
    OSStatus status = SecTrustCreateWithCertificates(certificates, policy, &trust);
    if (status != errSecSuccess || trust == NULL) {
        char message[64];
        snprintf(message, sizeof(message), "SecTrust not created: OSStatus %d", (int)status);
        reject(env, message);
        if (trust != NULL) CFRelease(trust);
        return NULL;
    }
    CFErrorRef error = NULL;
    jobjectArray verified = NULL;
    if (SecTrustEvaluateWithError(trust, &error)) {
        CFArrayRef chain = SecTrustCopyCertificateChain(trust);
        if (chain != NULL) {
            verified = toJava(env, chain);
            CFRelease(chain);
        }
        if (verified == NULL) reject(env, "SecTrust gave no chain");
    } else {
        rejectWithError(env, error, policy);
    }
    if (error != NULL) CFRelease(error);
    CFRelease(trust);
    return verified;
}

JNIEXPORT jobjectArray JNICALL Java_com_android_org_conscrypt_SecTrustManager_evaluate(
        JNIEnv* env, jclass clazz, jobjectArray chain, jstring host, jboolean server) {
    @autoreleasepool {
        CFArrayRef certificates = copyCertificates(env, chain);
        if (certificates == NULL) {
            reject(env, "A certificate of the chain can't be read");
            return NULL;
        }
        SecPolicyRef policy = copyPolicy(env, host, server);
        jobjectArray verified = NULL;
        if (policy == NULL) {
            reject(env, "No SSL policy for this host");
        } else {
            verified = evaluate(env, certificates, policy);
            CFRelease(policy);
        }
        CFRelease(certificates);
        return verified;
    }
}
