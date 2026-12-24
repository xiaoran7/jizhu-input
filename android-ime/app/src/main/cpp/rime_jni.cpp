#include <jni.h>
#include <memory>
#include "composer.h"

namespace {
// Android runs the IME in the main application process, with one active editor.
jizhu::Spellings spellings;
std::unique_ptr<jizhu::Composer> engine;

jstring toJava(JNIEnv* env, const std::string& value) {
    // The dictionary may contain supplementary Han characters. JNI's modified
    // UTF-8 is different from the UTF-8 returned by librime.
    auto bytes = env->NewByteArray(value.size());
    env->SetByteArrayRegion(bytes, 0, value.size(), reinterpret_cast<const jbyte*>(value.data()));
    auto stringClass = env->FindClass("java/lang/String");
    auto init = env->GetMethodID(stringClass, "<init>", "([BLjava/lang/String;)V");
    return static_cast<jstring>(env->NewObject(stringClass, init, bytes, env->NewStringUTF("UTF-8")));
}

std::string fromBytes(JNIEnv* env, jbyteArray bytes) {
    std::string result(env->GetArrayLength(bytes), 0);
    env->GetByteArrayRegion(bytes, 0, result.size(), reinterpret_cast<jbyte*>(result.data()));
    return result;
}

jobject currentState(JNIEnv* env);
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_tanner_jizhu_Rime_open(JNIEnv* env, jclass, jstring shared, jstring user, jboolean deploy) {
    if (!engine) {
        auto api = rime_get_api();
        auto distribution = env->GetStringUTFChars(shared, nullptr);
        auto profile = env->GetStringUTFChars(user, nullptr);
        bool initialized = spellings.load(distribution) && jizhu::initialize(api, distribution, profile, deploy);
        env->ReleaseStringUTFChars(shared, distribution);
        env->ReleaseStringUTFChars(user, profile);
        if (!initialized) return nullptr;
        engine = std::make_unique<jizhu::Composer>(api, spellings);
    }
    if (!engine->ready()) return nullptr;
    return env->NewStringUTF(engine->version());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_tanner_jizhu_Rime_clear(JNIEnv*, jclass, jboolean english, jboolean noLearning) {
    bool ok = engine->setNoLearning(noLearning);
    engine->clear(english);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_tanner_jizhu_Rime_setEnglishMode(JNIEnv* env, jclass, jboolean english) {
    if (!engine->setEnglishMode(english)) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Composer is busy");
    }
}

extern "C" JNIEXPORT jobject JNICALL
Java_dev_tanner_jizhu_Rime_setHabits(JNIEnv* env, jclass, jobjectArray triples) {
    auto read = [&](jsize index) {
        auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(triples, index));
        auto value = fromBytes(env, bytes);
        env->DeleteLocalRef(bytes);
        return value;
    };
    std::vector<jizhu::Suggestion> habits;
    const auto count = env->GetArrayLength(triples);
    for (jsize i = 0; i < count; i += 3) {
        habits.push_back({read(i), read(i + 1), read(i + 2)});
    }
    engine->setHabits(habits);
    return currentState(env);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_tanner_jizhu_Rime_remember(JNIEnv* env, jclass, jstring code, jbyteArray text) {
    auto spelling = env->GetStringUTFChars(code, nullptr);
    engine->history.remember(spelling, fromBytes(env, text));
    env->ReleaseStringUTFChars(code, spelling);
}

extern "C" JNIEXPORT jobject JNICALL
Java_dev_tanner_jizhu_Rime_step(JNIEnv* env, jclass, jint key, jint selection) {
    if (selection >= 0) {
        auto mode = key == 0 ? jizhu::Confirm::candidate :
                    key == ' ' ? jizhu::Confirm::space : jizhu::Confirm::punctuation;
        engine->select(selection, mode);
    } else if (key == 0xff51 || key == 0xff53) {
        auto caret = engine->caret();
        if (key == 0xff53) engine->move(caret + 1);
        else if (caret) engine->move(caret - 1);
    } else if (key == 0xff55 || key == 0xff56) {
        engine->page(key == 0xff55);
    } else {
        engine->key(key);
    }
    return currentState(env);
}

namespace {
jobject currentState(JNIEnv* env) {
    auto view = engine->view();
    if (view.caret < view.preedit.size()) view.preedit.insert(view.caret, "│");
    auto words = env->NewObjectArray(view.candidates.size(), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < view.candidates.size(); ++i) {
        env->SetObjectArrayElement(words, i, toJava(env, view.candidates[i]));
    }
    auto state = env->FindClass("dev/tanner/jizhu/Rime$State");
    auto init = env->GetMethodID(state, "<init>",
        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;ZZLjava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    return env->NewObject(state, init, toJava(env, view.input), toJava(env, view.preedit),
                          toJava(env, engine->takeCommit()), words, view.previous, view.next,
                          toJava(env, view.hint), toJava(env, engine->selection().kind),
                          toJava(env, engine->selection().spelling));
}
}
