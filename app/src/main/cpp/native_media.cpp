#include <jni.h>
#include <string>
#include <cerrno>
extern "C" {
#include <libavformat/avformat.h>
}

namespace {
std::string path(JNIEnv* env, jstring value) {
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}
}

extern "C" JNIEXPORT jint JNICALL
Java_com_pulsetube_core_engine_NativeMediaBridge_nativeMerge(
        JNIEnv* env, jobject, jstring videoPath, jstring audioPath, jstring outputPath, jobject cancelSignal) {
    jclass signalClass = env->GetObjectClass(cancelSignal);
    jmethodID getCancelled = signalClass ? env->GetMethodID(signalClass, "get", "()Z") : nullptr;
    AVFormatContext *video = nullptr, *audio = nullptr, *output = nullptr;
    AVPacket *videoPacket = av_packet_alloc(), *audioPacket = av_packet_alloc();
    int result = videoPacket && audioPacket && getCancelled ? 0 : AVERROR(ENOMEM);
    int videoIndex = -1, audioIndex = -1, outVideo = -1, outAudio = -1;
    const std::string videoName = path(env, videoPath);
    const std::string audioName = path(env, audioPath);
    const std::string outputName = path(env, outputPath);
    if (result >= 0 && (videoName.empty() || audioName.empty() || outputName.empty())) result = AVERROR(EINVAL);
    if (result >= 0) result = avformat_open_input(&video, videoName.c_str(), nullptr, nullptr);
    if (result >= 0) result = avformat_find_stream_info(video, nullptr);
    if (result >= 0) result = avformat_open_input(&audio, audioName.c_str(), nullptr, nullptr);
    if (result >= 0) result = avformat_find_stream_info(audio, nullptr);
    if (result >= 0) {
        videoIndex = av_find_best_stream(video, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
        audioIndex = av_find_best_stream(audio, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
        if (videoIndex < 0 || audioIndex < 0) result = AVERROR_STREAM_NOT_FOUND;
    }
    if (result >= 0) result = avformat_alloc_output_context2(&output, nullptr, nullptr, outputName.c_str());
    if (result >= 0 && !output) result = AVERROR_MUXER_NOT_FOUND;
    if (result >= 0) {
        AVStream* stream = avformat_new_stream(output, nullptr);
        if (!stream) result = AVERROR(ENOMEM);
        else {
            result = avcodec_parameters_copy(stream->codecpar, video->streams[videoIndex]->codecpar);
            stream->time_base = video->streams[videoIndex]->time_base;
            outVideo = stream->index;
        }
    }
    if (result >= 0) {
        AVStream* stream = avformat_new_stream(output, nullptr);
        if (!stream) result = AVERROR(ENOMEM);
        else {
            result = avcodec_parameters_copy(stream->codecpar, audio->streams[audioIndex]->codecpar);
            stream->time_base = audio->streams[audioIndex]->time_base;
            outAudio = stream->index;
        }
    }
    if (result >= 0 && !(output->oformat->flags & AVFMT_NOFILE)) result = avio_open(&output->pb, outputName.c_str(), AVIO_FLAG_WRITE);
    if (result >= 0) result = avformat_write_header(output, nullptr);
    bool videoDone = false, audioDone = false;
    auto readSelected = [](AVFormatContext* input, int selected, AVPacket* current) {
        int status;
        do {
            status = av_read_frame(input, current);
            if (status < 0) return status;
            if (current->stream_index != selected) av_packet_unref(current);
        } while (current->stream_index != selected);
        return status;
    };
    if (result >= 0) {
        result = readSelected(video, videoIndex, videoPacket);
        if (result == AVERROR_EOF) { videoDone = true; result = 0; }
    }
    if (result >= 0) {
        result = readSelected(audio, audioIndex, audioPacket);
        if (result == AVERROR_EOF) { audioDone = true; result = 0; }
    }
    while (result >= 0 && (!videoDone || !audioDone)) {
        if (env->CallBooleanMethod(cancelSignal, getCancelled) == JNI_TRUE) { result = AVERROR_EXIT; break; }
        const bool useVideo = audioDone || (!videoDone && av_compare_ts(
            videoPacket->dts == AV_NOPTS_VALUE ? videoPacket->pts : videoPacket->dts,
            video->streams[videoIndex]->time_base,
            audioPacket->dts == AV_NOPTS_VALUE ? audioPacket->pts : audioPacket->dts,
            audio->streams[audioIndex]->time_base) <= 0);
        AVFormatContext* input = useVideo ? video : audio;
        const int chosen = useVideo ? videoIndex : audioIndex;
        const int target = useVideo ? outVideo : outAudio;
        AVPacket* packet = useVideo ? videoPacket : audioPacket;
        if (packet->stream_index == chosen) {
            AVStream* src = input->streams[chosen];
            AVStream* dst = output->streams[target];
            av_packet_rescale_ts(packet, src->time_base, dst->time_base);
            packet->stream_index = target;
            packet->pos = -1;
            result = av_interleaved_write_frame(output, packet);
        }
        av_packet_unref(packet);
        if (result < 0) break;
        result = readSelected(input, chosen, packet);
        if (result == AVERROR_EOF) {
            if (useVideo) videoDone = true; else audioDone = true;
            result = 0;
        }
    }
    if (output && result >= 0) result = av_write_trailer(output);
    if (output && output->pb && !(output->oformat->flags & AVFMT_NOFILE)) avio_closep(&output->pb);
    avformat_free_context(output);
    avformat_close_input(&video);
    avformat_close_input(&audio);
    av_packet_free(&videoPacket);
    av_packet_free(&audioPacket);
    if (signalClass) env->DeleteLocalRef(signalClass);
    return result;
}
