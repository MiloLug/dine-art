/*
 * Copyright (C) 2005 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * The structs, enums and constants are ported from ResourceTypes.h, AssetManager2.h, Asset.h and
 * misc.h in this folder. The functions are ours: SPDX-License-Identifier: MIT.
 */

#ifndef ANDROIDFW_ANDROIDFW_C_API_H
#define ANDROIDFW_ANDROIDFW_C_API_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <sys/types.h>

#ifdef __APPLE__
// Apple's C has neither <uchar.h> nor off64_t.
#ifndef __cplusplus
typedef uint_least16_t char16_t;
#endif
typedef off_t off64_t;
#else
#include <uchar.h>
#endif

#ifdef __cplusplus
extern "C" {
#endif

struct ApkAssets;
struct Asset;
struct AssetDir;
struct AssetManager;
struct DynamicRefTable;
struct ResStringPool;
struct ResXMLParser;
struct ResXMLTree;
struct Theme;

// An index into the manager's ApkAssets. -1 is the invalid one.
typedef int32_t ApkAssetsCookie;

// Type of the data value.
enum {
    // The 'data' is either 0 or 1, specifying this resource is either
    // undefined or empty, respectively.
    TYPE_NULL = 0x00,
    // The 'data' holds a ResTable_ref, a reference to another resource
    // table entry.
    TYPE_REFERENCE = 0x01,
    // The 'data' holds an attribute resource identifier.
    TYPE_ATTRIBUTE = 0x02,
    // The 'data' holds an index into the containing resource table's
    // global value string pool.
    TYPE_STRING = 0x03,
    // The 'data' holds a single-precision floating point number.
    TYPE_FLOAT = 0x04,
    // The 'data' holds a complex number encoding a dimension value,
    // such as "100in".
    TYPE_DIMENSION = 0x05,
    // The 'data' holds a complex number encoding a fraction of a
    // container.
    TYPE_FRACTION = 0x06,
    // The 'data' holds a dynamic ResTable_ref, which needs to be
    // resolved before it can be used like a TYPE_REFERENCE.
    TYPE_DYNAMIC_REFERENCE = 0x07,
    // The 'data' holds an attribute resource identifier, which needs to be resolved
    // before it can be used like a TYPE_ATTRIBUTE.
    TYPE_DYNAMIC_ATTRIBUTE = 0x08,

    // Beginning of integer flavors...
    TYPE_FIRST_INT = 0x10,

    // The 'data' is a raw integer value of the form n..n.
    TYPE_INT_DEC = 0x10,
    // The 'data' is a raw integer value of the form 0xn..n.
    TYPE_INT_HEX = 0x11,
    // The 'data' is either 0 or 1, for input "false" or "true" respectively.
    TYPE_INT_BOOLEAN = 0x12,

    // Beginning of color integer flavors...
    TYPE_FIRST_COLOR_INT = 0x1c,

    // The 'data' is a raw integer value of the form #aarrggbb.
    TYPE_INT_COLOR_ARGB8 = 0x1c,
    // The 'data' is a raw integer value of the form #rrggbb.
    TYPE_INT_COLOR_RGB8 = 0x1d,
    // The 'data' is a raw integer value of the form #argb.
    TYPE_INT_COLOR_ARGB4 = 0x1e,
    // The 'data' is a raw integer value of the form #rgb.
    TYPE_INT_COLOR_RGB4 = 0x1f,

    // ...end of integer flavors.
    TYPE_LAST_COLOR_INT = 0x1f,

    // ...end of integer flavors.
    TYPE_LAST_INT = 0x1f
};

// Possible data values for TYPE_NULL.
enum {
    // The value is not defined.
    DATA_NULL_UNDEFINED = 0,
    // The value is explicitly defined as empty.
    DATA_NULL_EMPTY = 1
};

/**
 * Representation of a value in a resource, supplying type
 * information.
 */
struct Res_value
{
    // Number of bytes in this structure.
    uint16_t size;

    // Always set to 0.
    uint8_t res0;

    // One of the TYPE_ constants.
    uint8_t dataType;

    // The data for this item, as interpreted according to dataType.
    uint32_t data;
};

/**
 * This structure defines a span of style information associated with
 * a string in the pool.
 */
struct ResStringPool_span
{
    // This is the name of the span -- that is, the name of the XML
    // tag that defined it, as an index into the pool. RES_STRING_POOL_SPAN_END
    // indicates the end of an array of spans.
    uint32_t name;

    // The range of characters in the string that this span applies to.
    uint32_t firstChar, lastChar;
};

#define RES_STRING_POOL_SPAN_END 0xFFFFFFFFu

// A single key-value entry in a bag.
struct ResolvedBag_Entry {
  // The key, as described in ResTable_map::name.
  uint32_t key;

  struct Res_value value;

  // The resource ID of the origin style associated with the given entry.
  uint32_t style;

  // Which ApkAssets this entry came from.
  ApkAssetsCookie cookie;

  struct ResStringPool *key_pool;
  struct ResStringPool *type_pool;
};

// Holds a bag that has been merged with its parent, if one exists.
struct ResolvedBag {
  // Denotes the configuration axis that this bag varies with.
  // If a configuration changes with respect to one of these axis,
  // the bag should be reloaded.
  uint32_t type_spec_flags;

  // The number of entries in this bag. Access them by indexing into `entries`.
  uint32_t entry_count;

  // The array of entries for this bag. An empty array is a neat trick to force alignment
  // of the Entry structs that follow this structure and avoids a bunch of casts.
  struct ResolvedBag_Entry entries[0];
};

/**
 * Describes a particular resource configuration.
 */
struct ResTable_config
{
    // Number of bytes in this structure.
    uint32_t size;

    union {
        struct {
            // Mobile country code (from SIM).  0 means "any".
            uint16_t mcc;
            // Mobile network code (from SIM).  0 means "any".
            uint16_t mnc;
        };
        uint32_t imsi;
    };

    union {
        struct {
            // This field can take three different forms:
            // - \0\0 means "any".
            //
            // - Two 7 bit ascii values interpreted as ISO-639-1 language
            //   codes ('fr', 'en' etc. etc.). The high bit for both bytes is
            //   zero.
            //
            // - A single 16 bit little endian packed value representing an
            //   ISO-639-2 3 letter language code. This will be of the form:
            //
            //   {1, t, t, t, t, t, s, s, s, s, s, f, f, f, f, f}
            //
            //   bit[0, 4] = first letter of the language code
            //   bit[5, 9] = second letter of the language code
            //   bit[10, 14] = third letter of the language code.
            //   bit[15] = 1 always
            //
            // For backwards compatibility, languages that have unambiguous
            // two letter codes are represented in that format.
            //
            // The layout is always bigendian irrespective of the runtime
            // architecture.
            char language[2];

            // This field can take three different forms:
            // - \0\0 means "any".
            //
            // - Two 7 bit ascii values interpreted as 2 letter region
            //   codes ('US', 'GB' etc.). The high bit for both bytes is zero.
            //
            // - An UN M.49 3 digit region code. For simplicity, these are packed
            //   in the same manner as the language codes, though we should need
            //   only 10 bits to represent them, instead of the 15.
            //
            // The layout is always bigendian irrespective of the runtime
            // architecture.
            char country[2];
        };
        uint32_t locale;
    };

    union {
        struct {
            uint8_t orientation;
            uint8_t touchscreen;
            uint16_t density;
        };
        uint32_t screenType;
    };

    union {
        struct {
            uint8_t keyboard;
            uint8_t navigation;
            uint8_t inputFlags;
            uint8_t inputPad0;
        };
        uint32_t input;
    };

    union {
        struct {
            uint16_t screenWidth;
            uint16_t screenHeight;
        };
        uint32_t screenSize;
    };

    union {
        struct {
            uint16_t sdkVersion;
            // For now minorVersion must always be 0!!!  Its meaning
            // is currently undefined.
            uint16_t minorVersion;
        };
        uint32_t version;
    };

    union {
        struct {
            uint8_t screenLayout;
            uint8_t uiMode;
            uint16_t smallestScreenWidthDp;
        };
        uint32_t screenConfig;
    };

    union {
        struct {
            uint16_t screenWidthDp;
            uint16_t screenHeightDp;
        };
        uint32_t screenSizeDp;
    };

    // The ISO-15924 short name for the script corresponding to this
    // configuration. (eg. Hant, Latn, etc.). Interpreted in conjunction with
    // the locale field.
    char localeScript[4];

    // A single BCP-47 variant subtag. Will vary in length between 4 and 8
    // chars. Interpreted in conjunction with the locale field.
    char localeVariant[8];

    // An extension of screenConfig.
    union {
        struct {
            uint8_t screenLayout2;      // Contains round/notround qualifier.
            uint8_t colorMode;          // Wide-gamut, HDR, etc.
            uint16_t screenConfigPad2;  // Reserved padding.
        };
        uint32_t screenConfig2;
    };

    // If false and localeScript is set, it means that the script of the locale
    // was explicitly provided.
    //
    // If true, it means that localeScript was automatically computed.
    // localeScript may still not be set in this case, which means that we
    // tried but could not compute a script.
    bool localeScriptWasComputed;

    // The value of BCP 47 Unicode extension for key 'nu' (numbering system).
    // Varies in length from 3 to 8 chars. Zero-filled value.
    char localeNumberingSystem[8];
};

// The strings belong to the package and are not terminated. Utf8 strings are preferred, and only if
// they are unavailable are the Utf16 variants populated.
struct resource_name
{
    const char* package;
    size_t package_len;

    const char* type;
    const char16_t* type16;
    size_t type_len;

    const char* entry;
    const char16_t* entry16;
    size_t entry_len;
};

/* used when opening an asset */
enum AccessMode {
    ACCESS_UNKNOWN = 0,

    /* read chunks, and seek forward and backward */
    ACCESS_RANDOM,

    /* read sequentially, with an occasional forward seek */
    ACCESS_STREAMING,

    /* caller plans to ask for a read-only buffer with all data */
    ACCESS_BUFFER,
};

enum event_code_t {
    BAD_DOCUMENT = -1,
    START_DOCUMENT = 0,
    END_DOCUMENT = 1,

    FIRST_CHUNK_CODE = 0x0100,

    START_NAMESPACE = 0x0100,
    END_NAMESPACE = 0x0101,
    START_TAG = 0x0102,
    END_TAG = 0x0103,
    TEXT = 0x0104,
};

enum file_type {
    FILE_TYPE_UNKNOWN,
    FILE_TYPE_NONEXISTENT,       // i.e. ENOENT
    FILE_TYPE_REGULAR,
    FILE_TYPE_DIRECTORY,
    FILE_TYPE_CHARDEV,
    FILE_TYPE_BLOCKDEV,
    FILE_TYPE_FIFO,
    FILE_TYPE_SYMLINK,
    FILE_TYPE_SOCKET,
};

// Packages live as long as the process. NULL: the path holds no readable package.
const struct ApkAssets *ApkAssets_load(const char *path, bool system);
const struct ApkAssets *ApkAssets_loadDir(const char *path);

// Its functions and those of its themes don't lock a manager: a caller that shares it holds the lock,
// which isn't recursive.
struct AssetManager *AssetManager_new(void);
// Its themes are deleted before it.
void AssetManager_delete(struct AssetManager *asset_manager);
void AssetManager_lock(struct AssetManager *asset_manager);
void AssetManager_unlock(struct AssetManager *asset_manager);
void AssetManager_setConfiguration(struct AssetManager *asset_manager, const struct ResTable_config *config);
void AssetManager_getConfiguration(struct AssetManager *asset_manager, struct ResTable_config *out_config);
// filter_incompatible_configs is ignored.
bool AssetManager_setApkAssets(struct AssetManager *asset_manager, const struct ApkAssets *apk_assets[], size_t num_assets, bool invalidate_caches, bool filter_incompatible_configs);

const struct ResStringPool *AssetManager_getStringPoolForCookie(struct AssetManager *asset_manager, ApkAssetsCookie cookie);
// Valid until the next change of the manager.
const struct ResolvedBag *AssetManager_getBag(struct AssetManager *asset_manager, uint32_t resid);
// These two leave the outputs alone when they return the invalid cookie.
ApkAssetsCookie AssetManager_getResource(struct AssetManager *asset_manager, uint32_t resid,
                                         bool may_be_bag, uint16_t density_override,
                                         struct Res_value *out_value, struct ResTable_config *out_selected_config,
                                         uint32_t *out_flags);
// Writes out_last_reference only when it followed a reference.
ApkAssetsCookie AssetManager_resolveReference(struct AssetManager *asset_manager, ApkAssetsCookie cookie,
                                              struct Res_value *in_out_value, struct ResTable_config *in_out_selected_config,
                                              uint32_t *in_out_flags, uint32_t *out_last_reference);
// 0 for an unknown name. type and package stand in for what the name lacks.
uint32_t AssetManager_getResourceId(struct AssetManager *asset_manager, const char *name, const char *type, const char *package);
// Returns whether the id is known.
uint32_t AssetManager_getResourceName(struct AssetManager *asset_manager, uint32_t resid, struct resource_name *outName);
struct Theme *AssetManager_newTheme(struct AssetManager *asset_manager);
// For one call of ResXMLTree_new2, which takes it. NULL when the package has no table.
struct DynamicRefTable *AssetManager_getDynamicRefTableForCookie(struct AssetManager *asset_manager, ApkAssetsCookie cookie);
// filename counts from the root of the package, dirName from its assets folder.
struct Asset *AssetManager_openNonAsset(struct AssetManager *asset_manager, const char *filename, enum AccessMode mode);
struct AssetDir *AssetManager_openDir(struct AssetManager *asset_manager, const char *dirName);
// Ends with NULL. The caller frees each string and the array with free().
char **AssetManager_getLocales(struct AssetManager *asset_manager, bool exclude_system, bool merge_equivalent_languages);

int ResTable_config_diff(const struct ResTable_config *config, const struct ResTable_config *other);
bool ResTable_config_match(const struct ResTable_config *config, const struct ResTable_config *settings);
bool ResTable_config_isBetterThan(const struct ResTable_config *config, const struct ResTable_config *other, const struct ResTable_config *requested);
void ResTable_config_setBcp47Locale(struct ResTable_config *config, const char *locale);

struct ResStringPool *ResStringPool_new(const void *data, size_t size, bool copyData);
size_t ResStringPool_getSize(const struct ResStringPool *res_string_pool);
// NULL without a length: no such string, or, for string8At, a UTF-16 pool.
const char *ResStringPool_string8At(const struct ResStringPool *res_string_pool, size_t idx, size_t *outLen);
const char16_t *ResStringPool_stringAt(const struct ResStringPool *res_string_pool, size_t idx, size_t *outLen);
const struct ResStringPool_span *ResStringPool_styleAt(const struct ResStringPool *res_string_pool, size_t idx);
int32_t ResStringPool_getErrors(const struct ResStringPool *res_string_pool);
void ResStringPool_delete(const struct ResStringPool *res_string_pool);

void Theme_delete(struct Theme *theme);
void Theme_applyStyle(struct Theme *theme, uint32_t style, bool force);
// Leaves the outputs alone when it returns the invalid cookie.
ApkAssetsCookie Theme_getAttribute(const struct Theme *theme, uint32_t resID, struct Res_value *outValue, uint32_t *outTypeSpecFlags);
void Theme_setTo(struct Theme *theme, const struct Theme *other);

// The new descriptor is the caller's. -1: the asset has none, for example since it is compressed.
int Asset_openFileDescriptor(struct Asset *asset, off64_t *outStart, off64_t *outLength);
const void *Asset_getBuffer(struct Asset *asset, bool wordAligned);
int Asset_read(struct Asset *asset, void *buf, size_t count);
off64_t Asset_seek(struct Asset *asset, off_t offset, int whence);
size_t Asset_getLength(struct Asset *asset);
size_t Asset_getRemainingLength(struct Asset *asset);
void Asset_delete(struct Asset *asset);

size_t AssetDir_getFileCount(struct AssetDir *assetDir);
enum file_type AssetDir_getFileType(struct AssetDir *assetDir, int index);
const char *AssetDir_getFileName(struct AssetDir *assetDir, int index);
void AssetDir_delete(struct AssetDir *assetDir);

struct ResXMLTree *ResXMLTree_new2(struct DynamicRefTable *dynamicRefTable);
struct ResXMLTree *ResXMLTree_new(void);
// Without copyData the tree borrows the data.
void ResXMLTree_setTo(struct ResXMLTree *tree, const void *data, size_t size, bool copyData);
int32_t ResXMLTree_getError(const struct ResXMLTree *tree);
void ResXMLTree_delete(struct ResXMLTree *tree);
const struct ResStringPool *ResXMLTree_getStrings(struct ResXMLTree *tree);

// The tree must outlive its parsers.
struct ResXMLParser *ResXMLParser_new(const struct ResXMLTree *tree);
void ResXMLParser_restart(struct ResXMLParser *parser);
enum event_code_t ResXMLParser_next(struct ResXMLParser *parser);
int32_t ResXMLParser_getTextID(const struct ResXMLParser *parser);
int32_t ResXMLParser_getElementNamespaceID(const struct ResXMLParser *parser);
int ResXMLParser_getElementNameID(struct ResXMLParser *parser);
size_t ResXMLParser_getAttributeCount(const struct ResXMLParser *parser);
int32_t ResXMLParser_getAttributeNamespaceID(const struct ResXMLParser *parser, size_t idx);
uint32_t ResXMLParser_getAttributeNameID(const struct ResXMLParser *parser, size_t idx);
uint32_t ResXMLParser_getAttributeNameResID(const struct ResXMLParser *parser, size_t idx);
ssize_t ResXMLParser_indexOfAttribute(const struct ResXMLParser *parser, const char16_t *ns, size_t nsLen, const char16_t *attr, size_t attrLen);
int32_t ResXMLParser_getAttributeValueStringID(const struct ResXMLParser *parser, size_t idx);
uint32_t ResXMLParser_getLineNumber(const struct ResXMLParser *parser);
int32_t ResXMLParser_getAttributeDataType(const struct ResXMLParser *parser, size_t idx);
int32_t ResXMLParser_getAttributeData(const struct ResXMLParser *parser, size_t idx);
ssize_t ResXMLParser_indexOfID(const struct ResXMLParser *parser);
ssize_t ResXMLParser_indexOfClass(const struct ResXMLParser *parser);
ssize_t ResXMLParser_indexOfStyle(const struct ResXMLParser *parser);
void ResXMLParser_setSourceResourceId(struct ResXMLParser *parser, uint32_t resid);
uint32_t ResXMLParser_getSourceResId(const struct ResXMLParser *parser);
void ResXMLParser_getAttributeValue(const struct ResXMLParser *parser, size_t idx, struct Res_value *outValue);
void ResXMLParser_delete(struct ResXMLParser *parser);

// See AttributeResolution.h for the layout of the outputs. The bool is whether the library succeeded.
bool ResolveAttrs(struct Theme *theme, uint32_t def_style_attr, uint32_t def_style_res, uint32_t *src_values, size_t src_values_length, uint32_t *attrs, size_t attrs_length, uint32_t *out_values, uint32_t *out_indices);
void ApplyStyle(struct Theme *theme, struct ResXMLParser *xml_parser, uint32_t def_style_attr,
                uint32_t def_style_resid, const uint32_t *attrs, size_t attrs_length,
                uint32_t *out_values, uint32_t *out_indices);
bool RetrieveAttributes(struct AssetManager *asset_manager, struct ResXMLParser *xml_parser, uint32_t *attrs, size_t attrs_length, uint32_t *out_values, uint32_t *out_indices);

#ifdef __cplusplus
}
#endif

#endif  // ANDROIDFW_ANDROIDFW_C_API_H
