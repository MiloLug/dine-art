// SPDX-License-Identifier: MIT

#include "androidfw/androidfw_c_api.h"

#include <stdlib.h>
#include <string.h>

#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <type_traits>
#include <utility>
#include <vector>

#include <android-base/logging.h>
#include <androidfw/ApkAssets.h>
#include <androidfw/Asset.h>
#include <androidfw/AssetDir.h>
#include <androidfw/AssetManager2.h>
#include <androidfw/AssetsProvider.h>
#include <androidfw/AttributeResolution.h>
#include <androidfw/ResourceTypes.h>
#include <androidfw/misc.h>

// The handles that need more than the library's object. Every other one is a cast pointer to it.
struct AssetManager {
  std::mutex mutex;
  android::AssetManager2 impl;
};

struct DynamicRefTable {
  std::shared_ptr<const android::DynamicRefTable> impl;
};

namespace {

// Pointers to these go through without a copy.
#define SAME_SIZE(c_type, cxx_type) static_assert(sizeof(c_type) == sizeof(cxx_type) && \
                                                  alignof(c_type) == alignof(cxx_type))
#define SAME_FIELD(c_type, c_field, cxx_type, cxx_field) \
  static_assert(offsetof(c_type, c_field) == offsetof(cxx_type, cxx_field) && \
                sizeof(c_type::c_field) == sizeof(cxx_type::cxx_field))

SAME_SIZE(Res_value, android::Res_value);
SAME_FIELD(Res_value, size, android::Res_value, size);
SAME_FIELD(Res_value, res0, android::Res_value, res0);
SAME_FIELD(Res_value, dataType, android::Res_value, dataType);
SAME_FIELD(Res_value, data, android::Res_value, data);

SAME_SIZE(ResStringPool_span, android::ResStringPool_span);
SAME_FIELD(ResStringPool_span, name, android::ResStringPool_span, name);
SAME_FIELD(ResStringPool_span, firstChar, android::ResStringPool_span, firstChar);
SAME_FIELD(ResStringPool_span, lastChar, android::ResStringPool_span, lastChar);
static_assert(RES_STRING_POOL_SPAN_END == android::ResStringPool_span::END);

SAME_SIZE(ResolvedBag_Entry, android::ResolvedBag::Entry);
#define SAME_ENTRY_FIELD(field) \
  SAME_FIELD(ResolvedBag_Entry, field, android::ResolvedBag::Entry, field)
SAME_ENTRY_FIELD(key);
SAME_ENTRY_FIELD(value);
SAME_ENTRY_FIELD(style);
SAME_ENTRY_FIELD(cookie);
SAME_ENTRY_FIELD(key_pool);
SAME_ENTRY_FIELD(type_pool);

SAME_SIZE(ResolvedBag, android::ResolvedBag);
SAME_FIELD(ResolvedBag, type_spec_flags, android::ResolvedBag, type_spec_flags);
SAME_FIELD(ResolvedBag, entry_count, android::ResolvedBag, entry_count);
SAME_FIELD(ResolvedBag, entries, android::ResolvedBag, entries);

SAME_SIZE(ResTable_config, android::ResTable_config);
#define SAME_CONFIG_FIELD(field) SAME_FIELD(ResTable_config, field, android::ResTable_config, field)
SAME_CONFIG_FIELD(size);
SAME_CONFIG_FIELD(mcc);
SAME_CONFIG_FIELD(mnc);
SAME_CONFIG_FIELD(imsi);
SAME_CONFIG_FIELD(language);
SAME_CONFIG_FIELD(country);
SAME_CONFIG_FIELD(locale);
SAME_CONFIG_FIELD(orientation);
SAME_CONFIG_FIELD(touchscreen);
SAME_CONFIG_FIELD(density);
SAME_CONFIG_FIELD(screenType);
SAME_CONFIG_FIELD(keyboard);
SAME_CONFIG_FIELD(navigation);
SAME_CONFIG_FIELD(inputFlags);
SAME_FIELD(ResTable_config, inputPad0, android::ResTable_config, inputFieldPad0);
SAME_CONFIG_FIELD(screenWidth);
SAME_CONFIG_FIELD(screenHeight);
SAME_CONFIG_FIELD(screenSize);
SAME_CONFIG_FIELD(sdkVersion);
SAME_CONFIG_FIELD(minorVersion);
SAME_CONFIG_FIELD(version);
SAME_CONFIG_FIELD(screenLayout);
SAME_CONFIG_FIELD(uiMode);
SAME_CONFIG_FIELD(smallestScreenWidthDp);
SAME_CONFIG_FIELD(screenConfig);
SAME_CONFIG_FIELD(screenWidthDp);
SAME_CONFIG_FIELD(screenHeightDp);
SAME_CONFIG_FIELD(screenSizeDp);
SAME_CONFIG_FIELD(localeScript);
SAME_CONFIG_FIELD(localeVariant);
SAME_CONFIG_FIELD(screenLayout2);
SAME_CONFIG_FIELD(colorMode);
SAME_CONFIG_FIELD(screenConfigPad2);
SAME_CONFIG_FIELD(screenConfig2);
SAME_CONFIG_FIELD(localeScriptWasComputed);
SAME_CONFIG_FIELD(localeNumberingSystem);

SAME_SIZE(resource_name, android::AssetManager2::ResourceName);
#define SAME_NAME_FIELD(field) \
  SAME_FIELD(resource_name, field, android::AssetManager2::ResourceName, field)
SAME_NAME_FIELD(package);
SAME_NAME_FIELD(package_len);
SAME_NAME_FIELD(type);
SAME_NAME_FIELD(type16);
SAME_NAME_FIELD(type_len);
SAME_NAME_FIELD(entry);
SAME_NAME_FIELD(entry16);
SAME_NAME_FIELD(entry_len);

#define SAME_VALUE(name) static_assert(int{name} == int{android::Res_value::name})
SAME_VALUE(TYPE_NULL);
SAME_VALUE(TYPE_REFERENCE);
SAME_VALUE(TYPE_ATTRIBUTE);
SAME_VALUE(TYPE_STRING);
SAME_VALUE(TYPE_FLOAT);
SAME_VALUE(TYPE_DIMENSION);
SAME_VALUE(TYPE_FRACTION);
SAME_VALUE(TYPE_DYNAMIC_REFERENCE);
SAME_VALUE(TYPE_DYNAMIC_ATTRIBUTE);
SAME_VALUE(TYPE_FIRST_INT);
SAME_VALUE(TYPE_INT_DEC);
SAME_VALUE(TYPE_INT_HEX);
SAME_VALUE(TYPE_INT_BOOLEAN);
SAME_VALUE(TYPE_FIRST_COLOR_INT);
SAME_VALUE(TYPE_INT_COLOR_ARGB8);
SAME_VALUE(TYPE_INT_COLOR_RGB8);
SAME_VALUE(TYPE_INT_COLOR_ARGB4);
SAME_VALUE(TYPE_INT_COLOR_RGB4);
SAME_VALUE(TYPE_LAST_COLOR_INT);
SAME_VALUE(TYPE_LAST_INT);
SAME_VALUE(DATA_NULL_UNDEFINED);
SAME_VALUE(DATA_NULL_EMPTY);

#define SAME_MODE(name) static_assert(int{name} == int{android::Asset::name})
SAME_MODE(ACCESS_UNKNOWN);
SAME_MODE(ACCESS_RANDOM);
SAME_MODE(ACCESS_STREAMING);
SAME_MODE(ACCESS_BUFFER);

#define SAME_EVENT(name) static_assert(int{name} == int{android::ResXMLParser::name})
SAME_EVENT(BAD_DOCUMENT);
SAME_EVENT(START_DOCUMENT);
SAME_EVENT(END_DOCUMENT);
SAME_EVENT(FIRST_CHUNK_CODE);
SAME_EVENT(START_NAMESPACE);
SAME_EVENT(END_NAMESPACE);
SAME_EVENT(START_TAG);
SAME_EVENT(END_TAG);
SAME_EVENT(TEXT);

#define SAME_FILE_TYPE(name, cxx_name) static_assert(int{name} == int{android::cxx_name})
SAME_FILE_TYPE(FILE_TYPE_UNKNOWN, kFileTypeUnknown);
SAME_FILE_TYPE(FILE_TYPE_NONEXISTENT, kFileTypeNonexistent);
SAME_FILE_TYPE(FILE_TYPE_REGULAR, kFileTypeRegular);
SAME_FILE_TYPE(FILE_TYPE_DIRECTORY, kFileTypeDirectory);
SAME_FILE_TYPE(FILE_TYPE_CHARDEV, kFileTypeCharDev);
SAME_FILE_TYPE(FILE_TYPE_BLOCKDEV, kFileTypeBlockDev);
SAME_FILE_TYPE(FILE_TYPE_FIFO, kFileTypeFifo);
SAME_FILE_TYPE(FILE_TYPE_SYMLINK, kFileTypeSymlink);
SAME_FILE_TYPE(FILE_TYPE_SOCKET, kFileTypeSocket);

static_assert(std::is_same_v<ApkAssetsCookie, android::ApkAssetsCookie>);

#define CAST_BETWEEN(c_type, cxx_type) \
  inline cxx_type* cxx(c_type* p) { return reinterpret_cast<cxx_type*>(p); } \
  inline const cxx_type* cxx(const c_type* p) { return reinterpret_cast<const cxx_type*>(p); } \
  inline c_type* c(cxx_type* p) { return reinterpret_cast<c_type*>(p); } \
  inline const c_type* c(const cxx_type* p) { return reinterpret_cast<const c_type*>(p); }

CAST_BETWEEN(ApkAssets, android::ApkAssets)
CAST_BETWEEN(Asset, android::Asset)
CAST_BETWEEN(AssetDir, android::AssetDir)
CAST_BETWEEN(ResStringPool, android::ResStringPool)
CAST_BETWEEN(ResStringPool_span, android::ResStringPool_span)
CAST_BETWEEN(ResTable_config, android::ResTable_config)
CAST_BETWEEN(ResXMLParser, android::ResXMLParser)
CAST_BETWEEN(ResXMLTree, android::ResXMLTree)
CAST_BETWEEN(Res_value, android::Res_value)
CAST_BETWEEN(ResolvedBag, android::ResolvedBag)
CAST_BETWEEN(Theme, android::Theme)

using SelectedValue = android::AssetManager2::SelectedValue;

Res_value res_value(const SelectedValue& value) {
  return {.size = sizeof(Res_value), .res0 = 0, .dataType = value.type, .data = value.data};
}

// AssetManager2 holds only weak references: the one given away here keeps the package for good.
const ApkAssets* keep(android::ApkAssetsPtr apk_assets) {
  return c(apk_assets.release());
}

}  // namespace

const ApkAssets* ApkAssets_load(const char* path, bool system) {
  return keep(android::ApkAssets::Load(path, system ? android::PROPERTY_SYSTEM : 0U));
}

const ApkAssets* ApkAssets_loadDir(const char* path) {
  return keep(android::ApkAssets::Load(android::DirectoryAssetsProvider::Create(path)));
}

AssetManager* AssetManager_new(void) {
  return new AssetManager;
}

void AssetManager_delete(AssetManager* asset_manager) {
  delete asset_manager;
}

void AssetManager_lock(AssetManager* asset_manager) {
  asset_manager->mutex.lock();
}

void AssetManager_unlock(AssetManager* asset_manager) {
  asset_manager->mutex.unlock();
}

void AssetManager_setConfiguration(AssetManager* asset_manager, const ResTable_config* config) {
  asset_manager->impl.SetConfigurations({*cxx(config)});
}

void AssetManager_getConfiguration(AssetManager* asset_manager, ResTable_config* out_config) {
  *cxx(out_config) = asset_manager->impl.GetConfigurations().front();
}

bool AssetManager_setApkAssets(AssetManager* asset_manager, const ApkAssets* apk_assets[],
                               size_t num_assets, bool invalidate_caches,
                               bool /* filter_incompatible_configs */) {
  std::vector<android::AssetManager2::ApkAssetsPtr> list;
  list.reserve(num_assets);
  for (size_t i = 0; i < num_assets; i++) {
    list.push_back(android::AssetManager2::ApkAssetsPtr::fromExisting(cxx(apk_assets[i])));
  }
  auto operation = asset_manager->impl.StartOperation();
  return asset_manager->impl.SetApkAssets(list, invalidate_caches);
}

const ResStringPool* AssetManager_getStringPoolForCookie(AssetManager* asset_manager,
                                                         ApkAssetsCookie cookie) {
  return c(asset_manager->impl.GetStringPoolForCookie(cookie));
}

const ResolvedBag* AssetManager_getBag(AssetManager* asset_manager, uint32_t resid) {
  auto bag = asset_manager->impl.GetBag(resid);
  return bag.has_value() ? c(*bag) : nullptr;
}

ApkAssetsCookie AssetManager_getResource(AssetManager* asset_manager, uint32_t resid,
                                         bool may_be_bag, uint16_t density_override,
                                         Res_value* out_value, ResTable_config* out_selected_config,
                                         uint32_t* out_flags) {
  auto value = asset_manager->impl.GetResource(resid, may_be_bag, density_override);
  if (!value.has_value()) return android::kInvalidCookie;
  *out_value = res_value(*value);
  *cxx(out_selected_config) = value->config;
  *out_flags = value->flags;
  return value->cookie;
}

ApkAssetsCookie AssetManager_resolveReference(AssetManager* asset_manager, ApkAssetsCookie cookie,
                                              Res_value* in_out_value,
                                              ResTable_config* in_out_selected_config,
                                              uint32_t* in_out_flags,
                                              uint32_t* out_last_reference) {
  // Nothing to follow: out_last_reference stays, and the caller may have left the rest unset.
  if (in_out_value->dataType != TYPE_REFERENCE || in_out_value->data == 0) return cookie;

  SelectedValue value;
  value.cookie = cookie;
  value.data = in_out_value->data;
  value.type = in_out_value->dataType;
  value.flags = *in_out_flags;
  value.resid = 0;
  if (!asset_manager->impl.ResolveReference(value).has_value()) return android::kInvalidCookie;
  *in_out_value = res_value(value);
  *cxx(in_out_selected_config) = value.config;
  *in_out_flags = value.flags;
  *out_last_reference = value.resid;
  return value.cookie;
}

uint32_t AssetManager_getResourceId(AssetManager* asset_manager, const char* name, const char* type,
                                    const char* package) {
  auto resid = asset_manager->impl.GetResourceId(name, type, package);
  return resid.has_value() ? *resid : 0;
}

uint32_t AssetManager_getResourceName(AssetManager* asset_manager, uint32_t resid,
                                      resource_name* outName) {
  auto name = asset_manager->impl.GetResourceName(resid);
  if (!name.has_value()) return false;
  *outName = {
      .package = name->package,
      .package_len = name->package_len,
      .type = name->type,
      .type16 = name->type16,
      .type_len = name->type_len,
      .entry = name->entry,
      .entry16 = name->entry16,
      .entry_len = name->entry_len,
  };
  return true;
}

Theme* AssetManager_newTheme(AssetManager* asset_manager) {
  return c(asset_manager->impl.NewTheme().release());
}

DynamicRefTable* AssetManager_getDynamicRefTableForCookie(AssetManager* asset_manager,
                                                          ApkAssetsCookie cookie) {
  auto table = asset_manager->impl.GetDynamicRefTableForCookie(cookie);
  return table ? new DynamicRefTable{std::move(table)} : nullptr;
}

Asset* AssetManager_openNonAsset(AssetManager* asset_manager, const char* filename,
                                 AccessMode mode) {
  return c(asset_manager->impl.OpenNonAsset(filename, static_cast<android::Asset::AccessMode>(mode))
               .release());
}

AssetDir* AssetManager_openDir(AssetManager* asset_manager, const char* dirName) {
  return c(asset_manager->impl.OpenDir(dirName).release());
}

char** AssetManager_getLocales(AssetManager* asset_manager, bool exclude_system,
                               bool merge_equivalent_languages) {
  const std::set<std::string> locales =
      asset_manager->impl.GetResourceLocales(exclude_system, merge_equivalent_languages);
  char** array = static_cast<char**>(calloc(locales.size() + 1, sizeof(char*)));
  CHECK(array != nullptr);
  size_t i = 0;
  for (const std::string& locale : locales) {
    array[i] = strdup(locale.c_str());
    CHECK(array[i] != nullptr);
    i++;
  }
  return array;
}

int ResTable_config_diff(const ResTable_config* config, const ResTable_config* other) {
  return cxx(config)->diff(*cxx(other));
}

bool ResTable_config_match(const ResTable_config* config, const ResTable_config* settings) {
  return cxx(config)->match(*cxx(settings));
}

bool ResTable_config_isBetterThan(const ResTable_config* config, const ResTable_config* other,
                                  const ResTable_config* requested) {
  return cxx(config)->isBetterThan(*cxx(other), cxx(requested));
}

void ResTable_config_setBcp47Locale(ResTable_config* config, const char* locale) {
  cxx(config)->setBcp47Locale(locale);
}

ResStringPool* ResStringPool_new(const void* data, size_t size, bool copyData) {
  return c(new android::ResStringPool(data, size, copyData));
}

size_t ResStringPool_getSize(const ResStringPool* res_string_pool) {
  return cxx(res_string_pool)->size();
}

const char* ResStringPool_string8At(const ResStringPool* res_string_pool, size_t idx,
                                    size_t* outLen) {
  return android::UnpackOptionalString(cxx(res_string_pool)->string8At(idx), outLen);
}

const char16_t* ResStringPool_stringAt(const ResStringPool* res_string_pool, size_t idx,
                                       size_t* outLen) {
  return android::UnpackOptionalString(cxx(res_string_pool)->stringAt(idx), outLen);
}

const ResStringPool_span* ResStringPool_styleAt(const ResStringPool* res_string_pool, size_t idx) {
  auto spans = cxx(res_string_pool)->styleAt(idx);
  return spans.has_value() ? c(spans->unsafe_ptr()) : nullptr;
}

int32_t ResStringPool_getErrors(const ResStringPool* res_string_pool) {
  return cxx(res_string_pool)->getError();
}

void ResStringPool_delete(const ResStringPool* res_string_pool) {
  delete cxx(res_string_pool);
}

void Theme_delete(Theme* theme) {
  delete cxx(theme);
}

void Theme_applyStyle(Theme* theme, uint32_t style, bool force) {
  (void)cxx(theme)->ApplyStyle(style, force);
}

ApkAssetsCookie Theme_getAttribute(const Theme* theme, uint32_t resID, Res_value* outValue,
                                   uint32_t* outTypeSpecFlags) {
  auto value = cxx(theme)->GetAttribute(resID);
  if (!value.has_value()) return android::kInvalidCookie;
  *outValue = res_value(*value);
  *outTypeSpecFlags = value->flags;
  return value->cookie;
}

void Theme_setTo(Theme* theme, const Theme* other) {
  (void)cxx(theme)->SetTo(*cxx(other));
}

int Asset_openFileDescriptor(Asset* asset, off64_t* outStart, off64_t* outLength) {
  return cxx(asset)->openFileDescriptor(outStart, outLength);
}

const void* Asset_getBuffer(Asset* asset, bool wordAligned) {
  return cxx(asset)->getBuffer(wordAligned);
}

int Asset_read(Asset* asset, void* buf, size_t count) {
  return cxx(asset)->read(buf, count);
}

off64_t Asset_seek(Asset* asset, off_t offset, int whence) {
  return cxx(asset)->seek(offset, whence);
}

size_t Asset_getLength(Asset* asset) {
  return cxx(asset)->getLength();
}

size_t Asset_getRemainingLength(Asset* asset) {
  return cxx(asset)->getRemainingLength();
}

void Asset_delete(Asset* asset) {
  delete cxx(asset);
}

size_t AssetDir_getFileCount(AssetDir* assetDir) {
  return cxx(assetDir)->getFileCount();
}

file_type AssetDir_getFileType(AssetDir* assetDir, int index) {
  return static_cast<file_type>(cxx(assetDir)->getFileType(index));
}

const char* AssetDir_getFileName(AssetDir* assetDir, int index) {
  return cxx(assetDir)->getFileName(index).c_str();
}

void AssetDir_delete(AssetDir* assetDir) {
  delete cxx(assetDir);
}

ResXMLTree* ResXMLTree_new2(DynamicRefTable* dynamicRefTable) {
  const std::unique_ptr<DynamicRefTable> handle(dynamicRefTable);
  return c(new android::ResXMLTree(handle ? std::move(handle->impl) : nullptr));
}

ResXMLTree* ResXMLTree_new(void) {
  return c(new android::ResXMLTree);
}

void ResXMLTree_setTo(ResXMLTree* tree, const void* data, size_t size, bool copyData) {
  cxx(tree)->setTo(data, size, copyData);
}

int32_t ResXMLTree_getError(const ResXMLTree* tree) {
  return cxx(tree)->getError();
}

void ResXMLTree_delete(ResXMLTree* tree) {
  delete cxx(tree);
}

const ResStringPool* ResXMLTree_getStrings(ResXMLTree* tree) {
  return c(&cxx(tree)->getStrings());
}

ResXMLParser* ResXMLParser_new(const ResXMLTree* tree) {
  return c(new android::ResXMLParser(*cxx(tree)));
}

void ResXMLParser_restart(ResXMLParser* parser) {
  cxx(parser)->restart();
}

event_code_t ResXMLParser_next(ResXMLParser* parser) {
  return static_cast<event_code_t>(cxx(parser)->next());
}

int32_t ResXMLParser_getTextID(const ResXMLParser* parser) {
  return cxx(parser)->getTextID();
}

int32_t ResXMLParser_getElementNamespaceID(const ResXMLParser* parser) {
  return cxx(parser)->getElementNamespaceID();
}

int ResXMLParser_getElementNameID(ResXMLParser* parser) {
  return cxx(parser)->getElementNameID();
}

size_t ResXMLParser_getAttributeCount(const ResXMLParser* parser) {
  return cxx(parser)->getAttributeCount();
}

int32_t ResXMLParser_getAttributeNamespaceID(const ResXMLParser* parser, size_t idx) {
  return cxx(parser)->getAttributeNamespaceID(idx);
}

uint32_t ResXMLParser_getAttributeNameID(const ResXMLParser* parser, size_t idx) {
  return cxx(parser)->getAttributeNameID(idx);
}

uint32_t ResXMLParser_getAttributeNameResID(const ResXMLParser* parser, size_t idx) {
  return cxx(parser)->getAttributeNameResID(idx);
}

ssize_t ResXMLParser_indexOfAttribute(const ResXMLParser* parser, const char16_t* ns, size_t nsLen,
                                      const char16_t* attr, size_t attrLen) {
  return cxx(parser)->indexOfAttribute(ns, nsLen, attr, attrLen);
}

int32_t ResXMLParser_getAttributeValueStringID(const ResXMLParser* parser, size_t idx) {
  return cxx(parser)->getAttributeValueStringID(idx);
}

uint32_t ResXMLParser_getLineNumber(const ResXMLParser* parser) {
  return cxx(parser)->getLineNumber();
}

int32_t ResXMLParser_getAttributeDataType(const ResXMLParser* parser, size_t idx) {
  return cxx(parser)->getAttributeDataType(idx);
}

int32_t ResXMLParser_getAttributeData(const ResXMLParser* parser, size_t idx) {
  return cxx(parser)->getAttributeData(idx);
}

ssize_t ResXMLParser_indexOfID(const ResXMLParser* parser) {
  return cxx(parser)->indexOfID();
}

ssize_t ResXMLParser_indexOfClass(const ResXMLParser* parser) {
  return cxx(parser)->indexOfClass();
}

ssize_t ResXMLParser_indexOfStyle(const ResXMLParser* parser) {
  return cxx(parser)->indexOfStyle();
}

void ResXMLParser_setSourceResourceId(ResXMLParser* parser, uint32_t resid) {
  cxx(parser)->setSourceResourceId(resid);
}

uint32_t ResXMLParser_getSourceResId(const ResXMLParser* parser) {
  return cxx(parser)->getSourceResourceId();
}

void ResXMLParser_getAttributeValue(const ResXMLParser* parser, size_t idx, Res_value* outValue) {
  cxx(parser)->getAttributeValue(idx, cxx(outValue));
}

void ResXMLParser_delete(ResXMLParser* parser) {
  delete cxx(parser);
}

// As in AOSP's natives, one operation covers the many lookups of each of these three.
bool ResolveAttrs(Theme* theme, uint32_t def_style_attr, uint32_t def_style_res,
                  uint32_t* src_values, size_t src_values_length, uint32_t* attrs,
                  size_t attrs_length, uint32_t* out_values, uint32_t* out_indices) {
  auto operation = cxx(theme)->GetAssetManager()->StartOperation();
  return android::ResolveAttrs(cxx(theme), def_style_attr, def_style_res, src_values,
                               src_values_length, attrs, attrs_length, out_values, out_indices)
      .has_value();
}

void ApplyStyle(Theme* theme, ResXMLParser* xml_parser, uint32_t def_style_attr,
                uint32_t def_style_resid, const uint32_t* attrs, size_t attrs_length,
                uint32_t* out_values, uint32_t* out_indices) {
  auto operation = cxx(theme)->GetAssetManager()->StartOperation();
  (void)android::ApplyStyle(cxx(theme), cxx(xml_parser), def_style_attr, def_style_resid, attrs,
                            attrs_length, out_values, out_indices);
}

bool RetrieveAttributes(AssetManager* asset_manager, ResXMLParser* xml_parser, uint32_t* attrs,
                        size_t attrs_length, uint32_t* out_values, uint32_t* out_indices) {
  auto operation = asset_manager->impl.StartOperation();
  return android::RetrieveAttributes(&asset_manager->impl, cxx(xml_parser), attrs, attrs_length,
                                     out_values, out_indices)
      .has_value();
}
