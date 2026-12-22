#pragma once

#include <cstddef>
#include <cstdint>

using Bool = int;
constexpr Bool True = 1;
constexpr Bool False = 0;
using RimeSessionId = uintptr_t;

#define RIME_STRUCT_INIT(Type, value) ((value).data_size = sizeof(Type) - sizeof((value).data_size))

struct RimeTraits {
    int data_size;
    const char* shared_data_dir;
    const char* user_data_dir;
    const char* distribution_name;
    const char* distribution_code_name;
    const char* distribution_version;
    const char* app_name;
    const char** modules;
    int min_log_level;
    const char* log_dir;
};

struct RimeCommit {
    int data_size;
    char* text;
};

struct RimeCandidate {
    char* text;
    char* comment;
    void* reserved;
};

struct RimeMenu {
    int page_size;
    int page_no;
    Bool is_last_page;
    int highlighted_candidate_index;
    int num_candidates;
    RimeCandidate* candidates;
    const char* select_keys;
};

struct RimeComposition {
    int length;
    int cursor_pos;
    int sel_start;
    int sel_end;
    char* preedit;
};

struct RimeContext {
    int data_size;
    RimeComposition composition;
    RimeMenu menu;
    char* commit_text_preview;
    char** select_labels;
};

struct RimeCandidateListIterator {
    void* ptr;
    int index;
    RimeCandidate candidate;
};

struct RimeApi {
    void (*setup)(RimeTraits*);
    void (*initialize)(RimeTraits*);
    Bool (*start_maintenance)(Bool);
    void (*join_maintenance_thread)();
    RimeSessionId (*create_session)();
    void (*destroy_session)(RimeSessionId);
    Bool (*get_current_schema)(RimeSessionId, char*, size_t);
    Bool (*select_schema)(RimeSessionId, const char*);
    const char* (*get_version)();
    size_t (*get_caret_pos)(RimeSessionId);
    void (*set_caret_pos)(RimeSessionId, size_t);
    Bool (*process_key)(RimeSessionId, int, int);
    Bool (*select_candidate)(RimeSessionId, size_t);
    Bool (*commit_composition)(RimeSessionId);
    Bool (*get_commit)(RimeSessionId, RimeCommit*);
    void (*free_commit)(RimeCommit*);
    void (*clear_composition)(RimeSessionId);
    Bool (*candidate_list_from_index)(RimeSessionId, RimeCandidateListIterator*, int);
    Bool (*candidate_list_next)(RimeCandidateListIterator*);
    void (*candidate_list_end)(RimeCandidateListIterator*);
    Bool (*set_input)(RimeSessionId, const char*);
    const char* (*get_input)(RimeSessionId);
    Bool (*get_context)(RimeSessionId, RimeContext*);
    void (*free_context)(RimeContext*);
};
