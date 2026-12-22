# Osmat 数据接入

机杼保持独立部署。Osmat 通过用户明确配置的 Bearer 令牌访问机杼服务，不直接读取机杼数据库，也不会因为发现服务就自动同步原始输入。

## 握手

先请求 GET /v1/osmat/manifest。响应中的 protocol 固定为 jizhu-input.osmat.v1，capabilities 描述当前服务支持的读写动作。

请求需要携带 Authorization: Bearer user-token。

## 概览

GET /v1/osmat/overview 返回指定时间范围内的统计、输入模型版本、语音模型版本和训练集元数据。查询使用发生时间的左闭右开区间。

概览不会包含原始文本、payload 或录音。需要读取原始事件、语音纠错或训练样本时，Osmat 根据 manifest 继续调用现有的 /v1/input/* 接口。

训练集版本保留 as_of_ms 和 half_life_days。Osmat 可以据此展示训练任务使用的时间窗口，并在服务端生成样本后读取 time_weight。

## 选词

manifest 的 `selection_samples` 能力为只读。概览的 `statistics.input` 中，`candidate_accepted_count` 包含旧版选词，`completion_count`、`correction_count`、`personal_count` 和 `mixed_count` 分别统计带来源的补全、纠错、个人词和混输。统计仅覆盖服务已收到的事件。

经用户授权读取原始选词样本时使用 `GET /v1/input/training/selections`，参数与字段见 README 和架构文档。样本含误拼、原词和确认词，概览无需请求该接口。
