package com.hms.security.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hms.common.core.BizCode;
import com.hms.common.enums.UserType;
import com.hms.common.exception.BizException;
import com.hms.dao.entity.CustArchive;
import com.hms.dao.entity.EntAuth;
import com.hms.dao.entity.User;
import com.hms.dao.entity.UserDataScope;
import com.hms.dao.entity.UserRole;
import com.hms.dao.entity.RoleMenu;
import com.hms.dao.entity.Menu;
import com.hms.dao.entity.Role;
import com.hms.dao.mapper.CustArchiveMapper;
import com.hms.dao.mapper.EntAuthMapper;
import com.hms.dao.mapper.UserMapper;
import com.hms.dao.mapper.UserDataScopeMapper;
import com.hms.dao.mapper.UserRoleMapper;
import com.hms.dao.mapper.RoleMenuMapper;
import com.hms.dao.mapper.MenuMapper;
import com.hms.dao.mapper.RoleMapper;
import com.hms.security.context.LoginUser;
import com.hms.common.util.SnowflakeIdWorker;
import com.hms.security.jwt.JwtTokenService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 登录服务：院内/企业账号密码登录（Session）+ 小程序 code 换 openid 登录（JWT）。
 * 密码 BCrypt，失败5次锁定30分钟。
 *
 * @author hms
 */
@Slf4j
@Service
public class LoginService {

    private static final int MAX_FAIL = 5;
    private static final long LOCK_MINUTES = 30L;

    private final UserMapper userMapper;
    private final UserRoleMapper userRoleMapper;
    private final RoleMenuMapper roleMenuMapper;
    private final MenuMapper menuMapper;
    private final RoleMapper roleMapper;
    private final UserDataScopeMapper dataScopeMapper;
    private final EntAuthMapper entAuthMapper;
    private final CustArchiveMapper archiveMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService jwtTokenService;
    private final StringRedisTemplate redisTemplate;
    private final SnowflakeIdWorker idWorker = new SnowflakeIdWorker();

    /**
     * 构造登录服务。
     */
    public LoginService(UserMapper userMapper, UserRoleMapper userRoleMapper,
                        RoleMenuMapper roleMenuMapper, MenuMapper menuMapper,
                        RoleMapper roleMapper, UserDataScopeMapper dataScopeMapper,
                        EntAuthMapper entAuthMapper, CustArchiveMapper archiveMapper,
                        PasswordEncoder passwordEncoder, JwtTokenService jwtTokenService,
                        StringRedisTemplate redisTemplate) {
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.roleMenuMapper = roleMenuMapper;
        this.menuMapper = menuMapper;
        this.roleMapper = roleMapper;
        this.dataScopeMapper = dataScopeMapper;
        this.entAuthMapper = entAuthMapper;
        this.archiveMapper = archiveMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenService = jwtTokenService;
        this.redisTemplate = redisTemplate;
    }

    /**
     * Web 后台/企业端账号密码登录。
     *
     * @param institutionId 机构ID
     * @param username      用户名
     * @param password      明文密码
     * @param userType      用户类型：1院内 2企业
     * @return 登录用户信息
     */
    @Transactional(rollbackFor = Exception.class)
    public LoginUser loginPassword(Long institutionId, String username, String password, int userType) {
        User user = userMapper.selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getInstitutionId, institutionId)
                .eq(User::getUsername, username)
                .eq(User::getIsDeleted, 0));
        if (user == null) {
            throw new BizException(BizCode.NO_LOGIN, "账号或密码错误");
        }
        if (user.getLockUntil() != null && user.getLockUntil().isAfter(LocalDateTime.now())) {
            throw new BizException(BizCode.NO_LOGIN, "账号已锁定，请30分钟后重试");
        }
        if (user.getStatus() == null || user.getStatus() != 1) {
            throw new BizException(BizCode.NO_LOGIN, "账号已停用，请联系管理员");
        }
        if (!passwordEncoder.matches(password, user.getPassword())) {
            int fail = (user.getLoginFailCount() == null ? 0 : user.getLoginFailCount()) + 1;
            User upd = new User();
            upd.setId(user.getId());
            upd.setLoginFailCount(fail);
            if (fail >= MAX_FAIL) {
                upd.setLockUntil(LocalDateTime.now().plusMinutes(LOCK_MINUTES));
            }
            userMapper.updateById(upd);
            throw new BizException(BizCode.NO_LOGIN, "账号或密码错误");
        }
        User reset = new User();
        reset.setId(user.getId());
        reset.setLoginFailCount(0);
        reset.setLockUntil(null);
        userMapper.updateById(reset);
        return buildLoginUser(user, userType);
    }

    /**
     * 小程序登录：按 openid 查档案，不存在则创建待完善档案。
     *
     * @param institutionId 机构ID
     * @param openid        微信openid
     * @return 登录用户信息
     */
    @Transactional(rollbackFor = Exception.class)
    public LoginUser loginMiniApp(Long institutionId, String openid) {
        CustArchive archive = archiveMapper.selectOne(new LambdaQueryWrapper<CustArchive>()
                .eq(CustArchive::getInstitutionId, institutionId)
                .eq(CustArchive::getWxOpenid, openid)
                .eq(CustArchive::getIsDeleted, 0)
                .last("LIMIT 1"));
        if (archive == null) {
            archive = new CustArchive();
            archive.setId(idWorker.nextId());
            archive.setInstitutionId(institutionId);
            archive.setArchiveNo(generateArchiveNo(institutionId));
            archive.setName("待完善");
            archive.setGender(0);
            archive.setWxOpenid(openid);
            archive.setMergeStatus(0);
            archive.setCreatedBy(0L);
            archive.setCreatedAt(LocalDateTime.now());
            archiveMapper.insert(archive);
        }
        return LoginUser.builder()
                .userId(archive.getId())
                .institutionId(institutionId)
                .userType(UserType.CUSTOMER.getCode())
                .openid(openid)
                .dataLevel(1)
                .permissions(Collections.emptyList())
                .build();
    }

    /**
     * 手机号验证通过后回填 phone_hash。
     *
     * @param archiveId 档案ID
     * @param phoneHash 手机号哈希
     */
    public void bindPhoneHash(Long archiveId, String phoneHash) {
        CustArchive upd = new CustArchive();
        upd.setId(archiveId);
        upd.setPhoneHash(phoneHash);
        archiveMapper.updateById(upd);
    }

    /**
     * 构造登录用户：加载角色权限与数据权限。
     */
    private LoginUser buildLoginUser(User user, int userType) {
        List<Long> roleIds = userRoleMapper.selectList(new LambdaQueryWrapper<UserRole>()
                        .eq(UserRole::getUserId, user.getId()))
                .stream().map(UserRole::getRoleId).collect(Collectors.toList());
        Set<String> perms = new HashSet<>();
        if (!roleIds.isEmpty()) {
            List<Long> menuIds = roleMenuMapper.selectList(new LambdaQueryWrapper<RoleMenu>()
                            .in(RoleMenu::getRoleId, roleIds))
                    .stream().map(RoleMenu::getMenuId).collect(Collectors.toList());
            if (!menuIds.isEmpty()) {
                perms = menuMapper.selectList(new LambdaQueryWrapper<Menu>().in(Menu::getId, menuIds))
                        .stream().map(Menu::getMenuCode).collect(Collectors.toSet());
            }
        }
        int dataLevel = 1;
        List<UserDataScope> scopes = dataScopeMapper.selectList(
                new LambdaQueryWrapper<UserDataScope>()
                        .eq(UserDataScope::getUserId, user.getId()));
        for (UserDataScope s : scopes) {
            if (s.getStartTime() != null && s.getStartTime().isAfter(LocalDateTime.now())) {
                continue;
            }
            if (s.getEndTime() != null && s.getEndTime().isBefore(LocalDateTime.now())) {
                continue;
            }
            dataLevel = Math.min(dataLevel, s.getDataLevel());
        }
        Long companyId = null;
        if (userType == UserType.ENTERPRISE.getCode()) {
            List<EntAuth> auths = entAuthMapper.selectList(new LambdaQueryWrapper<EntAuth>()
                    .eq(EntAuth::getUserId, user.getId()).eq(EntAuth::getStatus, 1));
            if (!auths.isEmpty()) {
                companyId = auths.get(0).getCompanyId();
            }
        }
        return LoginUser.builder()
                .userId(user.getId())
                .institutionId(user.getInstitutionId())
                .campusId(user.getCampusId())
                .companyId(companyId)
                .userType(userType)
                .username(user.getUsername())
                .dataLevel(dataLevel)
                .permissions(new ArrayList<>(perms))
                .build();
    }

    /**
     * 按用户ID重新加载登录用户（refresh token 换取新 access token 时用，权限每次都重新查）。
     *
     * @param userId   用户ID
     * @param userType 用户类型：1院内 2企业
     * @return 登录用户信息
     */
    public LoginUser reload(Long userId, int userType) {
        User user = userMapper.selectById(userId);
        if (user == null || (user.getIsDeleted() != null && user.getIsDeleted() != 0)) {
            throw new BizException(BizCode.NO_LOGIN, "账号不存在或已停用，请重新登录");
        }
        if (user.getStatus() == null || user.getStatus() != 1) {
            throw new BizException(BizCode.NO_LOGIN, "账号已停用，请联系管理员");
        }
        if (user.getLockUntil() != null && user.getLockUntil().isAfter(LocalDateTime.now())) {
            throw new BizException(BizCode.NO_LOGIN, "账号已锁定，请30分钟后重试");
        }
        return buildLoginUser(user, userType);
    }

    /**
     * 生成档案号：总院生成，全院唯一，前缀统一使用 DA。
     */
    private String generateArchiveNo(Long institutionId) {
        String key = "hms:archive:no:" + institutionId;
        Long seq = redisTemplate.opsForValue().increment(key);
        return String.format("DA%08d", seq == null ? 1 : seq);
    }

    /**
     * 签发小程序 JWT 双令牌。
     *
     * @param user 登录用户
     * @return [accessToken, refreshToken]
     */
    public String[] issueTokens(LoginUser user) {
        return new String[]{
                jwtTokenService.issueAccessToken(user.getUserId(), user.getOpenid(), user.getInstitutionId()),
                jwtTokenService.issueRefreshToken(user.getUserId(), user.getOpenid(), user.getInstitutionId())
        };
    }
}
