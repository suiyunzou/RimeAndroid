// SPDX-FileCopyrightText: 2015 - 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

#include <rime_levers_api.h>

#include <cerrno>
#include <cstdint>
#include <exception>
#include <filesystem>
#include <string>
#include <string_view>
#include <system_error>

#include "jni-utils.h"
#include "objconv.h"

static RimeLeversApi* rime_get_levers_api() {
  return (RimeLeversApi*)rime_get_api()->find_module("levers")->get_api();
}

class SwitcherSettings {
 public:
  SwitcherSettings()
      : levers(rime_get_levers_api()),
        switcher(rime_get_levers_api()->switcher_settings_init()) {
    levers->load_settings((RimeCustomSettings*)switcher);
  }
  ~SwitcherSettings() {
    if (switcher)
      levers->custom_settings_destroy((RimeCustomSettings*)switcher);
  }

  std::vector<SchemaItem> availableSchemas() {
    std::vector<SchemaItem> result;
    RimeSchemaList list{};
    if (levers->get_available_schema_list(switcher, &list)) {
      result = SchemaItem::fromCList(list);
      levers->schema_list_destroy(&list);
    }
    return std::move(result);
  }

  std::vector<SchemaItem> selectedSchemas() {
    std::vector<SchemaItem> result;
    RimeSchemaList list{};
    if (levers->get_selected_schema_list(switcher, &list)) {
      result = SchemaItem::fromCList(list);
      levers->schema_list_destroy(&list);
    }
    return std::move(result);
  }

  bool selectSchemas(const std::vector<std::string>& schemas) {
    auto length = schemas.size();
    const char** input = new const char*[length];
    int i = 0;
    for (const auto& id : schemas) {
      input[i++] = id.c_str();
    }
    bool result =
        levers->select_schemas(switcher, input, static_cast<int>(length));
    if (result) {
      levers->save_settings((RimeCustomSettings*)switcher);
    }
    delete[] input;
    return result;
  }

  std::vector<std::string> userDictList() {
    std::vector<std::string> result;
    RimeUserDictIterator iter{};
    if (levers->user_dict_iterator_init(&iter)) {
      while (true) {
        auto name = levers->next_user_dict(&iter);
        if (!name) break;
        result.emplace_back(name);
      }
      levers->user_dict_iterator_destroy(&iter);
    }
    return result;
  }

  bool backupUserDict(std::string_view dictName) {
    return levers->backup_user_dict(dictName.data());
  }

  bool restoreUserDict(std::string_view snapshotFile) {
    return levers->restore_user_dict(snapshotFile.data());
  }

  int exportUserDict(std::string_view dictName, std::string_view textFile) {
    return levers->export_user_dict(dictName.data(), textFile.data());
  }

  int importUserDict(std::string_view dictName, std::string_view textFile) {
    return levers->import_user_dict(dictName.data(), textFile.data());
  }

 private:
  RimeLeversApi* levers;
  RimeSwitcherSettings* switcher;
};

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_osfans_trime_core_Rime_getAvailableRimeSchemaList(JNIEnv* env,
                                                           jclass /* thiz */) {
  SwitcherSettings switcher;
  return rimeSchemaListToJObjectArray(env, switcher.availableSchemas());
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_osfans_trime_core_Rime_getSelectedRimeSchemaList(JNIEnv* env,
                                                          jclass /* thiz */) {
  SwitcherSettings switcher;
  return rimeSchemaListToJObjectArray(env, switcher.selectedSchemas());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_selectRimeSchemas(JNIEnv* env,
                                                  jclass /* thiz */,
                                                  jobjectArray array) {
  SwitcherSettings switcher;
  return switcher.selectSchemas(stringArrayToStringVector(env, array));
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_osfans_trime_data_userdict_UserDictManager_getUserDictList(
    JNIEnv* env, jclass clazz) {
  SwitcherSettings switcher;
  return stringVectorToJStringArray(env, switcher.userDictList());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_data_userdict_UserDictManager_backupUserDict(
    JNIEnv* env, jclass clazz, jstring dict_name) {
  SwitcherSettings switcher;
  return switcher.backupUserDict(*CString(env, dict_name));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_data_userdict_UserDictManager_restoreUserDict(
    JNIEnv* env, jclass clazz, jstring snapshot_file) {
  SwitcherSettings switcher;
  return switcher.restoreUserDict(*CString(env, snapshot_file));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_osfans_trime_data_userdict_UserDictManager_exportUserDict(
    JNIEnv* env, jclass clazz, jstring dict_name, jstring text_file) {
  SwitcherSettings switcher;
  return switcher.exportUserDict(*CString(env, dict_name),
                                 *CString(env, text_file));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_osfans_trime_data_userdict_UserDictManager_importUserDict(
    JNIEnv* env, jclass clazz, jstring dict_name, jstring text_file) {
  SwitcherSettings switcher;
  return switcher.importUserDict(*CString(env, dict_name),
                                 *CString(env, text_file));
}

namespace {

// A user dict name is the file stem of `<name>.userdb` and nothing else: no
// separators and no leading dot, so the caller cannot address an arbitrary
// path through this entry point.
bool IsValidUserDictName(std::string_view name) {
  if (name.empty() || name.size() > 64 || name.front() == '.') {
    return false;
  }
  for (char ch : name) {
    const bool ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') ||
                    (ch >= '0' && ch <= '9') || ch == '_' || ch == '-' ||
                    ch == '.';
    if (!ok) {
      return false;
    }
  }
  return name.find("..") == std::string_view::npos;
}

}  // namespace

// Deletes `<user_data_dir>/<dict_name>.userdb` (one LevelDB directory).
//
// The caller must have stopped the engine first: `RimeDaemon.restartRimeAndAwaitReady`
// finalizes librime, which destroys every session and therefore closes each
// user db (the `LevelDb` destructor releases the LevelDB lock).  Removing the
// directory while an engine still holds it would leave that engine writing to
// unlinked files, so this entry point deliberately does not try to close
// anything itself and reports "still in use" instead of pretending to succeed.
//
// Returns 0 removed, 1 nothing to remove, 2 invalid name, 3 invalid directory,
// 4 removal failed.
extern "C" JNIEXPORT jint JNICALL
Java_com_osfans_trime_data_userdict_UserDictManager_removeUserDict(
    JNIEnv* env, jclass clazz, jstring dict_name, jstring user_data_dir) {
  if (dict_name == nullptr || user_data_dir == nullptr) {
    return 2;
  }
  const std::string name = CString(env, dict_name);
  const std::string directory = CString(env, user_data_dir);
  if (!IsValidUserDictName(name)) {
    return 2;
  }
  std::error_code error;
  if (directory.empty() || !std::filesystem::is_directory(directory, error) ||
      error) {
    return 3;
  }
  const std::filesystem::path target =
      std::filesystem::path(directory) / (name + ".userdb");
  const std::filesystem::path root =
      std::filesystem::path(directory).lexically_normal();
  const std::filesystem::path normalized = target.lexically_normal();
  if (normalized.parent_path() != root) {
    return 2;
  }
  if (!std::filesystem::exists(normalized, error) || error) {
    return 1;
  }
  std::uintmax_t removed = 0;
  try {
    removed = std::filesystem::remove_all(normalized);
  } catch (const std::exception&) {
    return 4;
  }
  return removed > 0 ? 0 : 1;
}
