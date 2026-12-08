package com.xiaozhi.voice.protocol.packet;

/**
 * 群组操作类型。
 */
public enum GroupAction {
    /** 创建群组。 */
    CREATE,
    /** 加入群组（可能带密码）。 */
    JOIN,
    /** 离开群组。 */
    LEAVE,
    /** 请求群组列表。 */
    LIST,
    /** 邀请玩家。 */
    INVITE,
    INVITE_SENT,
    INVITE_OPEN,
    INVITE_ACCEPT,
    INVITE_DECLINE,
    /** 踢出成员。 */
    KICK,
    /** 解散群组（仅所有者）。 */
    DISBAND,
    /** 服务端推送的群组信息更新。 */
    UPDATE
}
