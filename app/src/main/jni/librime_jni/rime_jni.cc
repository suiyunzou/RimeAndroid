// SPDX-FileCopyrightText: 2015 - 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

#include <rime_api.h>

#include <memory>
#include <string>
#include <vector>

#include <rime/candidate.h>
#include <rime/context.h>
#include <rime/menu.h>
#include <rime/service.h>
#include <rime/setup.h>

#include "candidate_stream.h"
#include "core/number_memory.h"
#include "frontend.h"
#include "jni-utils.h"
#include "objconv.h"
#include "session.h"

#define MAX_BUFFER_LENGTH 2048

extern void rime_require_module_lua();
extern void rime_require_module_octagram();
extern void rime_require_module_predict();
extern void rime_require_module_liyu();
// librime is compiled as a static library, we have to link modules explicitly
static void declare_librime_module_dependencies() {
  rime_require_module_lua();
  rime_require_module_octagram();
  rime_require_module_predict();
  rime_require_module_liyu();
}

// The bundled liyu plugin lives in this repository rather than in
// librime/plugins, so RIME_EXTRA_MODULES does not list it and the default
// module loading pass never calls its initialize().  Registering the module is
// not enough: it only runs on load.  Add it once the defaults are up, which
// keeps every stock component available.
static void load_bundled_liyu_module() {
  static const char* kLiyuModule[] = {"liyu", nullptr};
  rime::LoadModules(kLiyuModule);
}

class Rime {
 public:
  Rime() : rime(rime_get_api()) {}
  Rime(Rime const&) = delete;
  void operator=(Rime const&) = delete;

  static Rime& Instance() {
    static Rime instance;
    return instance;
  }

  void startup(bool fullCheck,
               const RimeNotificationHandler& notificationHandler) {
    if (!rime) return;
    const char* userDir = getenv("RIME_USER_DATA_DIR");
    const char* sharedDir = getenv("RIME_SHARED_DATA_DIR");
    const char* versionName = getenv("RIME_DISTRIBUTION_VERSION");

    RIME_STRUCT(RimeTraits, trime_traits)
    trime_traits.shared_data_dir = sharedDir;
    trime_traits.user_data_dir = userDir;
    trime_traits.log_dir = "";  // set empty log_dir to log to logcat only
    trime_traits.app_name = "rime.trime";
    trime_traits.distribution_name = "Trime";
    trime_traits.distribution_code_name = "trime";
    trime_traits.distribution_version = versionName;

    rime->setup(&trime_traits);
    rime->initialize(&trime_traits);
    load_bundled_liyu_module();
    rime->set_notification_handler(notificationHandler, GlobalRef->jvm);
    rime->start_maintenance(fullCheck);
  }

  bool deploySchema(std::string_view schemaFile) {
    return rime->deploy_schema(schemaFile.data());
  }

  bool deployConfigFile(std::string_view configFile,
                        std::string_view versionKey) {
    return rime->deploy_config_file(configFile.data(), versionKey.data());
  }

  bool processKey(int keycode, int mask) {
    return rime->process_key(session(), keycode, mask);
  }

  bool simulateKeySequence(const std::string& sequence) {
    return rime->simulate_key_sequence(session(), sequence.data());
  }

  bool commitComposition() { return rime->commit_composition(session()); }

  void clearComposition() { rime->clear_composition(session()); }

  std::unique_ptr<CommitProto> commit() {
    RIME_STRUCT(RimeCommit, data)
    if (rime->get_commit(session(), &data)) {
      auto p = std::make_unique<CommitProto>(&data);
      rime->free_commit(&data);
      return p;
    }
    return std::make_unique<CommitProto>();
  }

  std::unique_ptr<ContextProto> context(bool includeMenu = true) {
    RIME_STRUCT(RimeContext, data)
    auto s = session();
    if (rime->get_context(s, &data)) {
      auto input = rime->get_input(s);
      auto caretPos = rime->get_caret_pos(s);
      auto p =
          std::make_unique<ContextProto>(&data, input, caretPos, includeMenu);
      rime->free_context(&data);
      return p;
    }
    return std::make_unique<ContextProto>();
  }

  std::unique_ptr<StatusProto> status() {
    RIME_STRUCT(RimeStatus, data)
    if (rime->get_status(session(), &data)) {
      auto p = std::make_unique<StatusProto>(&data);
      rime->free_status(&data);
      return p;
    }
    return std::make_unique<StatusProto>();
  }

  void setOption(std::string_view key, bool value) {
    rime->set_option(session(), key.data(), value);
  }

  bool getOption(std::string_view key) {
    return rime->get_option(session(), key.data());
  }

  std::string currentSchemaId() {
    char result[MAX_BUFFER_LENGTH];
    return rime->get_current_schema(session(), result, MAX_BUFFER_LENGTH)
               ? result
               : "";
  }

  std::vector<SchemaItem> schemaList() {
    std::vector<SchemaItem> result;
    RimeSchemaList list{};
    if (rime->get_schema_list(&list)) {
      result = SchemaItem::fromCList(list);
      rime->free_schema_list(&list);
    }
    return std::move(result);
  }

  bool selectSchema(std::string_view schemaId) {
    return rime->select_schema(session(), schemaId.data());
  }

  std::string rawInput() {
    auto cStr = rime->get_input(session());
    return cStr ? cStr : "";
  }

  size_t caretPosition() { return rime->get_caret_pos(session()); }

  void setCaretPosition(size_t caretPos) {
    rime->set_caret_pos(session(), caretPos);
  }

  bool selectCandidate(size_t index, bool global) {
    if (global) {
      return rime->select_candidate(session(), index);
    } else {
      return rime->select_candidate_on_current_page(session(), index);
    }
  }

  bool deleteCandidate(size_t index, bool global) {
    if (global) {
      return rime->delete_candidate(session(), index);
    } else {
      return rime->delete_candidate_on_current_page(session(), index);
    }
  }

  bool changePage(bool backward) {
    return rime->change_page(session(), backward);
  }

  std::vector<CandidateProto> getCandidates(int startIndex, int limit) {
    std::vector<CandidateProto> result;
    result.reserve(limit);
    RimeCandidateListIterator iter{};
    if (rime->candidate_list_from_index(session(), &iter, startIndex)) {
      int count = 0;
      while (rime->candidate_list_next(&iter)) {
        if (count >= limit) break;
        result.emplace_back(iter.candidate);
        ++count;
      }
      rime->candidate_list_end(&iter);
    }
    return std::move(result);
  }

  std::tuple<int, int, std::vector<CandidateProto>> getBulkCandidates() {
    constexpr int limit = 16;
    auto list = getCandidates(0, limit);
    // use -1 to indicate it's not sure how many candidates now
    auto size = list.size() < limit ? list.size() : -1;
    auto highlighted = rime_get_highlighted_candidate_index(session());
    return std::make_tuple(size, highlighted, std::move(list));
  }

  // 直通打包候选流：顺序完全沿用原生翻译与过滤器给出的顺序（ranker 已经
  // 排过序），这里只做线性搬运，不再按桶重排；桶只作为记录字段输出。
  // 返回的打包器内部缓冲会被下一次调用覆写，调用方（JNI）必须立刻把它
  // 包成 ByteBuffer 交出去。
  CandidateStreamPacker& packCandidateStream(int startIndex, int limit) {
    auto& packer = candidateStreamPacker();
    // 负起点会让 candidate_list_from_index 走到 size_t 下溢的下标上，
    // 统一夹到 0；limit <= 0 视为空页，上限夹到打包器容量。
    if (startIndex < 0) startIndex = 0;
    if (limit < 0) limit = 0;
    if (limit > static_cast<int>(kCandidateStreamMaxRecords)) {
      limit = static_cast<int>(kCandidateStreamMaxRecords);
    }
    packer.Begin(static_cast<size_t>(limit));

    auto sid = session();
    auto highlighted =
        static_cast<int>(rime_get_highlighted_candidate_index(sid));
    // 内部菜单指针在循环外解析一次：公开 C API 的 RimeCandidate 不带类型
    // 与分数（rime_candidate_copy 把 reserved 恒置 NULL），类型只能回到
    // 这里取，而每条候选都重查一次会话表没有意义。没有会话或没有菜单时
    // 为 nullptr，桶按"类型未知"落到兜底。
    rime::Menu* menu = internalMenu(sid);
    // 候选经由 std::function 回调交给打包器：整条链路只有"生产一条记录"与
    // "消费一条记录"两个动作，跨语言边界仍然是 0 次（最后只有一个
    // DirectByteBuffer 交出去）。
    auto sink = packer.MakeSink();
    int total = 0;
    RimeCandidateListIterator iter{};
    if (rime->candidate_list_from_index(sid, &iter, startIndex)) {
      int count = 0;
      while (count < limit && rime->candidate_list_next(&iter)) {
        StreamCandidate candidate{};
        candidate.text = iter.candidate.text;
        candidate.comment = iter.candidate.comment;
        candidate.ordinal = static_cast<uint32_t>(startIndex + count);
        // 此刻 iterator 刚取过这一下标，菜单里已经备好该候选，
        // GetCandidateAt 只是向量取值，不会再推进翻译。
        auto index = static_cast<size_t>(startIndex + count);
        if (menu) {
          if (auto view = menu->GetCandidateAt(index)) {
            candidate.type = view->type().c_str();
            candidate.score = static_cast<float>(view->quality());
          }
        }
        if (!sink(candidate)) {
          // limit 已夹到打包器容量，正常不会走到这里；真满了就停手，
          // total 随之按"未填满"口径计算。
          break;
        }
        ++count;
      }
      rime->candidate_list_end(&iter);
      // 与旧的 getBulkCandidates() 同一口径：没填满 limit 说明列表已到
      // 尽头，总数就是条数；填满了则不知道后面还有多少，报 -1。
      total = count < limit ? count : -1;
    }
    packer.Finish(total, highlighted);
    return packer;
  }

  void exit() {
    session_.reset();
    rime->finalize();
  }

  bool sync() {
    session_.reset();
    return rime->sync_user_data();
  }

 private:
  RimeApi* rime;
  std::shared_ptr<SessionHolder> session_;

  // 取回 librime 内部菜单，仅用于读取候选类型串与 quality：公开 C API 的
  // RimeCandidate 只有 text/comment。无会话、无上下文或没有菜单时返回
  // nullptr，调用方按"类型未知"处理，绝不抛异常。
  rime::Menu* internalMenu(RimeSessionId sid) {
    rime::an<rime::Session> holder(
        rime::Service::instance().GetSession(sid));
    if (!holder) return nullptr;
    rime::Context* context = holder->context();
    if (!context || !context->HasMenu()) return nullptr;
    return context->composition().back().menu.get();
  }

  RimeSessionId session(bool requestNewSession = true) {
    if (!session_ && requestNewSession) {
      try {
        auto newSession = std::make_shared<SessionHolder>();
        session_ = newSession;
      } catch (...) {
        session_ = nullptr;
      }
    }
    if (!session_) {
      return 0;
    }
    return session_->id();
  }
};

GlobalRefSingleton* GlobalRef;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* jvm, void* reserved) {
  GlobalRef = new GlobalRefSingleton(jvm);
  declare_librime_module_dependencies();
  return JNI_VERSION_1_6;
}

namespace {
// Set explicitly by the host so the store works even when the engine has not
// been started yet (the settings screen lists entries from its own process).
std::string g_number_memory_dir;
void BindNumberMemoryStore();
}  // namespace

extern "C" JNIEXPORT void JNICALL Java_com_osfans_trime_core_Rime_startupRime(
    JNIEnv* env, jclass clazz, jstring shared_dir, jstring user_dir,
    jstring version_name, jboolean full_check) {
  // for rime shared data dir
  setenv("RIME_SHARED_DATA_DIR", CString(env, shared_dir), 1);
  // for rime user data dir
  setenv("RIME_USER_DATA_DIR", CString(env, user_dir), 1);
  setenv("RIME_DISTRIBUTION_VERSION", CString(env, version_name), 1);

  auto notificationHandler = [](void* context_object, RimeSessionId session_id,
                                const char* message_type,
                                const char* message_value) {
    auto env = GlobalRef->AttachEnv();
    int type = 0;  // unknown
    if (strcmp(message_type, "schema") == 0) {
      type = 1;
    } else if (strcmp(message_type, "option") == 0) {
      type = 2;
    } else if (strcmp(message_type, "deploy") == 0) {
      type = 3;
    }
    auto vararg = JRef<jobjectArray>(
        env, env->NewObjectArray(1, GlobalRef->Object, nullptr));
    env->SetObjectArrayElement(vararg, 0, JString(env, message_value));
    env->CallStaticVoidMethod(GlobalRef->Rime, GlobalRef->HandleRimeMessage,
                              type, *vararg);
  };

  Rime::Instance().startup(full_check, notificationHandler);
  // The engine components resolve the same singleton, so binding here is what
  // makes the processor and translator see the deployed user directory.
  BindNumberMemoryStore();
}

extern "C" JNIEXPORT void JNICALL
Java_com_osfans_trime_core_Rime_exitRime(JNIEnv* env, jclass /* thiz */) {
  Rime::Instance().exit();
}

// deployment
extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_deployRimeSchemaFile(JNIEnv* env,
                                                     jclass /* thiz */,
                                                     jstring schema_file) {
  return Rime::Instance().deploySchema(*CString(env, schema_file));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_deployRimeConfigFile(JNIEnv* env,
                                                     jclass /* thiz */,
                                                     jstring file_name,
                                                     jstring version_key) {
  return Rime::Instance().deployConfigFile(*CString(env, file_name),
                                           *CString(env, version_key));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_syncRimeUserData(JNIEnv* env,
                                                 jclass /* thiz */) {
  return Rime::Instance().sync();
}

// input
extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_processRimeKey(JNIEnv* env, jclass /* thiz */,
                                               jint keycode, jint mask) {
  return Rime::Instance().processKey(keycode, mask);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_commitRimeComposition(JNIEnv* env,
                                                      jclass /* thiz */) {
  return Rime::Instance().commitComposition();
}

extern "C" JNIEXPORT void JNICALL
Java_com_osfans_trime_core_Rime_clearRimeComposition(JNIEnv* env,
                                                     jclass /* thiz */) {
  Rime::Instance().clearComposition();
}

// output
extern "C" JNIEXPORT jobject JNICALL
Java_com_osfans_trime_core_Rime_getRimeCommit(JNIEnv* env, jclass /* thiz */) {
  auto commit = Rime::Instance().commit();
  return rimeCommitToJObject(env, *commit);
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_osfans_trime_core_Rime_getRimeContext(JNIEnv* env, jclass /* thiz */) {
  auto context = Rime::Instance().context();
  return rimeContextToJObject(env, *context);
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_osfans_trime_core_Rime_getRimeStatus(JNIEnv* env, jclass /* thiz */) {
  auto status = Rime::Instance().status();
  return rimeStatusToJObject(env, *status);
}

// runtime options
extern "C" JNIEXPORT void JNICALL Java_com_osfans_trime_core_Rime_setRimeOption(
    JNIEnv* env, jclass /* thiz */, jstring option, jboolean value) {
  Rime::Instance().setOption(*CString(env, option), value);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_getRimeOption(JNIEnv* env, jclass /* thiz */,
                                              jstring option) {
  return Rime::Instance().getOption(*CString(env, option));
}

// number memory
namespace {

void BindNumberMemoryStore() {
  if (!g_number_memory_dir.empty()) {
    rime::liyu::NumberMemoryStore::Instance().SetDirectory(g_number_memory_dir);
    return;
  }
  rime::path dir = rime::Service::instance().deployer().user_data_dir;
  if (!dir.empty()) {
    rime::liyu::NumberMemoryStore::Instance().SetDirectory(
        dir.to_utf8_string());
  }
}

}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_osfans_trime_core_Rime_setNumberMemoryDirectory(JNIEnv* env,
                                                         jclass /* thiz */,
                                                         jstring directory) {
  g_number_memory_dir = *CString(env, directory);
  BindNumberMemoryStore();
}

extern "C" JNIEXPORT void JNICALL
Java_com_osfans_trime_core_Rime_configureNumberMemory(JNIEnv* /* env */,
                                                      jclass /* thiz */,
                                                      jint max_entries,
                                                      jint expire_days,
                                                      jint half_life_days,
                                                      jint min_length) {
  BindNumberMemoryStore();
  auto& store = rime::liyu::NumberMemoryStore::Instance();
  store.SetLimits(static_cast<size_t>(max_entries < 1 ? 1 : max_entries),
                  expire_days, half_life_days);
  store.SetMinLength(static_cast<size_t>(min_length < 1 ? 1 : min_length));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_upsertNumberMemory(JNIEnv* env,
                                                   jclass /* thiz */,
                                                   jstring text,
                                                   jint source) {
  BindNumberMemoryStore();
  return rime::liyu::NumberMemoryStore::Instance().Upsert(
      *CString(env, text), static_cast<uint8_t>(source == 1 ? 1 : 0));
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_osfans_trime_core_Rime_listNumberMemory(JNIEnv* env,
                                                 jclass /* thiz */) {
  BindNumberMemoryStore();
  const auto entries = rime::liyu::NumberMemoryStore::Instance().List();
  jobjectArray result =
      env->NewObjectArray(static_cast<jsize>(entries.size()),
                          env->FindClass("java/lang/String"), nullptr);
  if (result == nullptr) {
    return nullptr;
  }
  jsize index = 0;
  for (const auto& entry : entries) {
    std::string line = entry.key;
    line.push_back('\t');
    line += entry.raw;
    line.push_back('\t');
    line += std::to_string(entry.last_used);
    line.push_back('\t');
    line += std::to_string(entry.use_count);
    line.push_back('\t');
    line += std::to_string(static_cast<int>(entry.source));
    // 词条带用户输入的原文，可能含被按字节截断的非法 UTF-8（数字记忆 raw 上限 64 字节）。
    // NewStringUTF 对坏序列直接 abort runtime，键盘进程死亡（BUG-04 页面卡死的根因之一）；
    // 这里走宽松转换，坏字节落成 U+FFFD。
    jstring item = JStringFromUtf8Lenient(env, line);
    env->SetObjectArrayElement(result, index++, item);
    env->DeleteLocalRef(item);
  }
  return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_deleteNumberMemory(JNIEnv* env,
                                                   jclass /* thiz */,
                                                   jstring key) {
  BindNumberMemoryStore();
  return rime::liyu::NumberMemoryStore::Instance().Remove(*CString(env, key));
}

extern "C" JNIEXPORT void JNICALL
Java_com_osfans_trime_core_Rime_clearNumberMemory(JNIEnv* /* env */,
                                                  jclass /* thiz */) {
  BindNumberMemoryStore();
  rime::liyu::NumberMemoryStore::Instance().Clear();
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_osfans_trime_core_Rime_getRimeSchemaList(JNIEnv* env,
                                                  jclass /* thiz */) {
  return rimeSchemaListToJObjectArray(env, Rime::Instance().schemaList());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_osfans_trime_core_Rime_getCurrentRimeSchema(JNIEnv* env,
                                                     jclass /* thiz */) {
  return env->NewStringUTF(Rime::Instance().currentSchemaId().c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_selectRimeSchema(JNIEnv* env, jclass /* thiz */,
                                                 jstring schema_id) {
  return Rime::Instance().selectSchema(*CString(env, schema_id));
}

// testing
extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_simulateRimeKeySequence(JNIEnv* env,
                                                        jclass /* thiz */,
                                                        jstring key_sequence) {
  return Rime::Instance().simulateKeySequence(CString(env, key_sequence));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_osfans_trime_core_Rime_getRimeRawInput(JNIEnv* env,
                                                jclass /* thiz */) {
  return env->NewStringUTF(Rime::Instance().rawInput().data());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_osfans_trime_core_Rime_getRimeCaretPos(JNIEnv* env,
                                                jclass /* thiz */) {
  return static_cast<jint>(Rime::Instance().caretPosition());
}

extern "C" JNIEXPORT void JNICALL
Java_com_osfans_trime_core_Rime_setRimeCaretPos(JNIEnv* env, jclass /* thiz */,
                                                jint caret_pos) {
  Rime::Instance().setCaretPosition(caret_pos);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_selectRimeCandidate(JNIEnv* env,
                                                    jclass /* thiz */,
                                                    jint index,
                                                    jboolean global) {
  return Rime::Instance().selectCandidate(index, global);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_deleteRimeCandidate(JNIEnv* env,
                                                    jclass /* thiz */,
                                                    jint index,
                                                    jboolean global) {
  return Rime::Instance().deleteCandidate(index, global);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_osfans_trime_core_Rime_changeRimeCandidatePage(JNIEnv* env,
                                                        jclass clazz,
                                                        jboolean backward) {
  return Rime::Instance().changePage(backward);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_osfans_trime_core_Rime_getRimeCandidates(JNIEnv* env, jclass clazz,
                                                  jint start_index,
                                                  jint limit) {
  return rimeCandidateListToJObjectArray(
      env, Rime::Instance().getCandidates(start_index, limit));
}

// 零拷贝候选流：整页候选（记录 + 文本）一次写进进程级 arena，Java 侧只
// 拿到一个指向它的只读 DirectByteBuffer，不再逐条 NewObject/NewStringUTF。
extern "C" JNIEXPORT jobject JNICALL
Java_com_osfans_trime_core_Rime_getRimeCandidateStream(JNIEnv* env,
                                                       jclass /* thiz */,
                                                       jint start_index,
                                                       jint limit) {
  auto& packer = Rime::Instance().packCandidateStream(start_index, limit);
  // arena 归打包器所有，下一次调用会覆写它；Kotlin 侧必须在同一按键周期
  // 内读完，不得跨周期持有这个 ByteBuffer（见 candidate_stream.h）。
  auto direct =
      JRef(env, env->NewDirectByteBuffer(packer.data(),
                                         static_cast<jlong>(packer.size())));
  if (!*direct) {
    // 只剩 OOM：JVM 已经抛过 OutOfMemoryError，这里不再覆盖异常。
    return nullptr;
  }
  // NewDirectByteBuffer 造出的是可写视图；转成只读副本再交出去。副本与
  // 原缓冲共享同一块 native 内存（仍是零拷贝），但消费方改不动 arena。
  return env->CallObjectMethod(*direct,
                               GlobalRef->ByteBufferAsReadOnlyBuffer);
}

// 批量路径的元信息：commit + composition + status，不含候选。候选改走
// getRimeCandidateStream，所以这里不准备菜单页（等价于 pagingMode=false
// 的 context），避免每次按键白算一遍候选布局。
extern "C" JNIEXPORT jobject JNICALL
Java_com_osfans_trime_core_Rime_getRimeSnapshot(JNIEnv* env,
                                                jclass /* thiz */) {
  auto& rime = Rime::Instance();
  auto commit = rime.commit();
  auto context = rime.context(false);
  auto status = rime.status();
  auto jCommit = JRef(env, rimeCommitToJObject(env, *commit));
  auto jComposition =
      JRef(env, rimeCompositionToJObject(env, context->composition));
  auto jStatus = JRef(env, rimeStatusToJObject(env, *status));
  // 三个局部引用由上面的 JRef 管到函数结束，快照对象在它们失效前已构造好。
  return rimeSnapshotToJObject(env, *jCommit, *jComposition, *jStatus);
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_osfans_trime_core_Rime_getRimeResponse(JNIEnv* env, jclass clazz,
                                                jboolean paging_mode) {
  auto commit = Rime::Instance().commit();
  // the menu is only needed in paging mode, otherwise its candidates would be
  // duplicated by the bulk candidates query below
  auto context = Rime::Instance().context(paging_mode);
  auto status = Rime::Instance().status();
  auto jCommit = JRef(env, rimeCommitToJObject(env, *commit));
  auto jComposition =
      JRef(env, rimeCompositionToJObject(env, context->composition));
  auto jStatus = JRef(env, rimeStatusToJObject(env, *status));
  // keep the local references alive until RimeResponse is constructed below
  jobject jCandidates = nullptr;
  if (paging_mode) {
    // the candidate layout is queried right where the page is built, so the
    // consumer does not need a separate rime option round-trip per key
    auto& rime = Rime::Instance();
    bool is_horizontal_layout =
        rime.getOption("_linear") || rime.getOption("_horizontal");
    jCandidates =
        rimeCandidatesPagedToJObject(env, context->menu, is_horizontal_layout);
  } else {
    auto [size, highlighted, list] = Rime::Instance().getBulkCandidates();
    auto jList =
        JRef<jobjectArray>(env, rimeCandidateListToJObjectArray(env, list));
    jCandidates =
        env->NewObject(GlobalRef->CandidatesBulk, GlobalRef->CandidatesBulkInit,
                       size, highlighted, *jList);
  }
  return rimeResponseToJObject(env, jCommit, jComposition, jCandidates,
                               jStatus);
}
