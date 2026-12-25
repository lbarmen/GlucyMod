/* JugglucoNGmod, Nightscout (MOD-HOOK:ns-retry-gate): included once, by net/watchserver/uploader.cpp, right after its
   nightpostclass and treatmentbackoffmin. */
#pragma once

/* May the treatments go before the hold after a failed pass is over? The rules are in Kotlin (mod/nightscout/
   ModTreatmentRetry), asked through NightPost.modTreatmentsDue. A yes starts the delays anew: early tries of an outage
   would otherwise drive them to 240 min, and the first refusal after it would cost four hours. When the method is
   missing or throws the answer is no: the hold stays as it is. Only the uploader thread calls this. */
static bool modTreatmentsDue(JNIEnv *env) {
    if(env==nullptr||nightpostclass==nullptr)
        return false;
    const static jmethodID mid=env->GetStaticMethodID(nightpostclass,"modTreatmentsDue","()Z");
    const bool due=mid!=nullptr&&env->CallStaticBooleanMethod(nightpostclass,mid)==JNI_TRUE;
    if(env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
        }
    if(due)
        treatmentbackoffmin=0;
    return due;
    }
