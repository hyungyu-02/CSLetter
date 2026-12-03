-- 커리큘럼 출처 교체 (source-audit-v1.2.md 반영분) — 운영 DB 1회성 스크립트
-- 대상: JSON에서 출처가 바뀐 토픽 중 아직 Letter가 없는 64개 (#21, #22, #23, #30, #36, #38, #39, #40, #45, #47, #48, #49, #54, #56, #57, #62, #66, #67, #71, #94, #99, #101, #110, #112, #116, #141, #155, #162, #170, #173, #178, #180, #184, #190, #195, #197, #202, #204, #218, #222, #223, #227, #228, #233, #238, #251, #253, #258, #291, #309, #311, #325, #326, #327, #328, #334, #338, #339, #342, #344, #348, #350, #355, #371)
-- 제외: 이미 생성된 토픽 7개 (#4, #5, #9, #10, #12, #17, #18) — Letter가 발송·보관 중이라 출처 변경이 의미 없음
-- 안전장치: Letter가 있거나 generation_sources가 기존 출처를 참조하는 토픽은 건드리지 않음.
--          예상 건수와 다르면 예외로 전체 롤백.
BEGIN;
SELECT pg_advisory_xact_lock(739621087);  -- CurriculumImporter와 같은 락

CREATE TEMP TABLE new_sources(topic_id uuid NOT NULL, url varchar(2000) NOT NULL) ON COMMIT DROP;
INSERT INTO new_sources(topic_id, url) VALUES
  ('87889437-df89-5971-b646-2d82ef71f96e'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-mechanisms.pdf'),
  ('09e736ca-c9ed-5b8f-9600-c029366750bb'::uuid, 'https://man7.org/linux/man-pages/man2/fork.2.html'),
  ('09e736ca-c9ed-5b8f-9600-c029366750bb'::uuid, 'https://man7.org/linux/man-pages/man2/execve.2.html'),
  ('09e736ca-c9ed-5b8f-9600-c029366750bb'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-api.pdf'),
  ('240aec75-89f2-5782-9e90-5240808bf6c0'::uuid, 'https://www.rfc-editor.org/rfc/rfc4632.html'),
  ('240aec75-89f2-5782-9e90-5240808bf6c0'::uuid, 'https://docs.aws.amazon.com/vpc/latest/userguide/configure-subnets.html'),
  ('b7a6fcf5-6938-5a99-b562-3fccaf6353de'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/threads-intro.pdf'),
  ('1c103d8c-1fbb-5049-8ef9-cf9202a5ef1a'::uuid, 'https://docs.docker.com/engine/'),
  ('4bca317b-a182-5c8a-84d0-214ff0fe6da6'::uuid, 'https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/MemoryMXBean.html'),
  ('5c91d710-36c2-557b-9d83-845eb957c679'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-sched.pdf'),
  ('61e9375b-ec7f-5221-99f4-3ca85e69ae20'::uuid, 'https://man7.org/linux/man-pages/man2/getrlimit.2.html'),
  ('b68b8a06-b0ec-520b-910c-7d1078a3ccc1'::uuid, 'https://docs.docker.com/learn/content/what-is-a-container/'),
  ('b68b8a06-b0ec-520b-910c-7d1078a3ccc1'::uuid, 'https://docs.docker.com/learn/content/how-image-layers-and-the-build-cache-work/'),
  ('dd92c060-c5f6-59e9-a37e-48cb17801e33'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/vm-tlbs.pdf'),
  ('dad0888d-5a95-56cd-9313-70d6477c43c0'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/vm-intro.pdf'),
  ('dad0888d-5a95-56cd-9313-70d6477c43c0'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/vm-beyondphys.pdf'),
  ('36198d2a-7496-5c52-9dc6-cb124648474e'::uuid, 'https://man7.org/linux/man-pages/man7/inode.7.html'),
  ('36198d2a-7496-5c52-9dc6-cb124648474e'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/file-implementation.pdf'),
  ('63f8c593-eba3-56e4-94f4-9c74c6630964'::uuid, 'https://docs.docker.com/learn/content/how-image-layers-and-the-build-cache-work/'),
  ('63f8c593-eba3-56e4-94f4-9c74c6630964'::uuid, 'https://docs.docker.com/engine/storage/drivers/'),
  ('02d2bd51-f251-5422-af2d-d9ee1a171a22'::uuid, 'https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/MemoryMXBean.html'),
  ('97d01862-5389-5b3a-bdf7-ed26c8538645'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/vm-api.pdf'),
  ('fc6fd48b-eb5d-58f6-be14-a2d6fe6e7869'::uuid, 'https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html'),
  ('fc6fd48b-eb5d-58f6-be14-a2d6fe6e7869'::uuid, 'https://docs.oracle.com/javase/tutorial/java/generics/erasure.html'),
  ('0258add8-ec96-5e13-b0ce-68c77a533794'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/threads-intro.pdf'),
  ('17fe69a8-16a8-5370-bd82-2f07349ed34b'::uuid, 'https://man7.org/linux/man-pages/man7/signal.7.html'),
  ('361d3496-77d1-5d9e-a627-0599d7b63a2c'::uuid, 'https://docs.oracle.com/javase/specs/jls/se21/html/jls-11.html'),
  ('86b28060-9459-5e33-943e-48623f796764'::uuid, 'https://man7.org/linux/man-pages/man7/socket.7.html'),
  ('503c6d45-f454-5425-b205-4d39292db1b4'::uuid, 'https://docs.docker.com/learn/content/share-your-image-on-docker-hub/'),
  ('503c6d45-f454-5425-b205-4d39292db1b4'::uuid, 'https://docs.docker.com/docker-hub/repos/'),
  ('a035a703-32a1-5e0f-9122-d595cb83f961'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-mechanisms.pdf'),
  ('91c081c1-ecaf-541d-a18a-03e8a80ae97b'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-mechanisms.pdf'),
  ('4a70b124-5618-5cae-8510-e409fee57a0e'::uuid, 'https://man7.org/linux/man-pages/man7/epoll.7.html'),
  ('4a70b124-5618-5cae-8510-e409fee57a0e'::uuid, 'https://man7.org/linux/man-pages/man2/select.2.html'),
  ('593f1555-92db-5ac3-babf-fe201a83a40f'::uuid, 'https://docs.oracle.com/en/java/javase/21/vm/java-virtual-machine-technology-overview.html'),
  ('b5087bfe-5daa-5a25-abbd-b444309026bb'::uuid, 'https://docs.spring.io/spring-framework/reference/testing.html'),
  ('b5087bfe-5daa-5a25-abbd-b444309026bb'::uuid, 'https://docs.docker.com/learn/content/what-is-a-container/'),
  ('5c1db773-76c2-5046-9349-eee8c5cc3169'::uuid, 'https://docs.spring.io/spring-security/reference/servlet/oauth2/login/index.html'),
  ('2be4ea43-9fca-5151-baf8-a42af72e691b'::uuid, 'https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/circuit-breaker.html'),
  ('dfb00d04-8cf5-5a89-a7d7-00a6d5cb5843'::uuid, 'https://developer.mozilla.org/en-US/docs/Web/Security/Attacks/XSS'),
  ('035cdf6b-59be-52ef-91d1-4b2bd3f71ff7'::uuid, 'https://docs.aws.amazon.com/xray/latest/devguide/aws-xray.html'),
  ('c0ed5430-8165-54b4-9747-d25eac6a7717'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html'),
  ('48b0c322-8e3d-589e-bd07-20594de638d0'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/devops-guidance/devops-guidance.html'),
  ('8d06b585-f283-5f23-b25c-4a568b0a5d0f'::uuid, 'https://docs.aws.amazon.com/whitepapers/latest/aws-overview/types-of-cloud-computing.html'),
  ('1e49ad7a-0685-5a28-a481-41eed5b50d58'::uuid, 'https://docs.docker.com/learn/content/share-your-image-on-docker-hub/'),
  ('d7f129a6-382f-53fb-b91b-bea6ad16e3b0'::uuid, 'https://docs.docker.com/dhi/explore/security-concepts/digests/'),
  ('d7f129a6-382f-53fb-b91b-bea6ad16e3b0'::uuid, 'https://docs.docker.com/reference/cli/docker/image/pull/'),
  ('105acb65-7c82-5abb-891f-f60ca83161be'::uuid, 'https://docs.aws.amazon.com/xray/latest/devguide/aws-xray.html'),
  ('07dc68ab-8d80-50a6-9ba0-83b660ec4448'::uuid, 'https://docs.aws.amazon.com/xray/latest/devguide/aws-xray.html'),
  ('a127cb42-4a09-530d-bc96-1a58952e84bf'::uuid, 'https://docs.aws.amazon.com/vpc/latest/userguide/configure-subnets.html'),
  ('a127cb42-4a09-530d-bc96-1a58952e84bf'::uuid, 'https://docs.aws.amazon.com/vpc/latest/userguide/VPC_Route_Tables.html'),
  ('44f8a599-770f-5cc8-b59b-741bf4773a61'::uuid, 'https://kubernetes.io/docs/concepts/architecture/leases/'),
  ('838bced6-0c32-509a-8755-a13b49e86bcf'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html'),
  ('7674a747-582d-5acb-ad8d-037c10e773ce'::uuid, 'https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/retry-backoff.html'),
  ('022b9c26-42c0-57c4-8a76-0513fd13c31e'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html'),
  ('9bc0ce78-da30-5255-8bb0-968b76f7ccdf'::uuid, 'https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/retry-backoff.html'),
  ('9bc0ce78-da30-5255-8bb0-968b76f7ccdf'::uuid, 'https://docs.aws.amazon.com/sdkref/latest/guide/feature-retry-behavior.html'),
  ('c52a2967-79c3-5e37-8fbe-7d2602a12862'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html'),
  ('6964074a-e840-5cf6-bc95-e75298008feb'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html'),
  ('aaf79d5b-5243-5652-aecb-e6e504af9269'::uuid, 'https://man7.org/linux/man-pages/man5/proc.5.html'),
  ('1bb761e3-ad01-571e-aea2-8ba36e1b44b5'::uuid, 'https://www.rfc-editor.org/rfc/rfc6265.html'),
  ('1bb761e3-ad01-571e-aea2-8ba36e1b44b5'::uuid, 'https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/Cookies'),
  ('a155a371-c452-5d90-a45e-9c9f5e22ceb3'::uuid, 'https://pages.cs.wisc.edu/~remzi/OSTEP/vm-intro.pdf'),
  ('39fde1c8-1379-5d2e-a9ee-dfd7886a733d'::uuid, 'https://developer.mozilla.org/en-US/docs/Web/Security/Attacks/SSRF'),
  ('2fbdf057-e9ca-5dd7-aa51-d70e92b22db4'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/framework.html'),
  ('25f63d4a-3d0b-5385-a197-08f64137f3bf'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/framework.html'),
  ('b2d1515f-fe82-5fc1-b93a-0599529549bc'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html'),
  ('e7411ee3-362b-5ade-a73b-2ff8b5fa191f'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/framework.html'),
  ('658c83e9-b4b6-57f1-aee7-98f5ec007423'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html'),
  ('d9f6cd32-3176-5d5f-8152-b3311942c998'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/framework.html'),
  ('d9f6cd32-3176-5d5f-8152-b3311942c998'::uuid, 'https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/WhatIsCloudWatch.html'),
  ('c2bbf2d6-d952-585d-b028-9d72a17159e0'::uuid, 'https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/transactional-outbox.html'),
  ('716fddf5-9892-5479-a40f-df5510780bcc'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html'),
  ('b3c62c6c-bb7a-52b0-985c-33b4c641c945'::uuid, 'https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/saga-orchestration.html'),
  ('b3c62c6c-bb7a-52b0-985c-33b4c641c945'::uuid, 'https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/saga-choreography.html'),
  ('074a7d43-fedc-5f8c-ad71-a1bb8fdd4315'::uuid, 'https://kubernetes.io/docs/concepts/workloads/autoscaling/horizontal-pod-autoscale/'),
  ('52157a2e-80dd-5213-a409-3e9fdc5bbfcf'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html'),
  ('c3e65695-6d87-588b-b111-43038b0736fb'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html'),
  ('9dba1377-b3ee-57c5-9096-5a36740a9fe6'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/framework.html'),
  ('3c070fde-6e55-5d0f-b414-7663d048d786'::uuid, 'https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html'),
  ('126a8bd9-e864-567b-9301-1502a007c598'::uuid, 'https://man7.org/linux/man-pages/man5/systemd.service.5.html'),
  ('126a8bd9-e864-567b-9301-1502a007c598'::uuid, 'https://docs.docker.com/engine/containers/start-containers-automatically/');

CREATE TEMP TABLE target_topics ON COMMIT DROP AS
SELECT DISTINCT n.topic_id FROM new_sources n
JOIN topics t ON t.id = n.topic_id
WHERE t.status IN ('PENDING','DEFERRED')
  AND NOT EXISTS (SELECT 1 FROM letters l WHERE l.topic_id = n.topic_id)
  AND NOT EXISTS (SELECT 1 FROM topic_generation_jobs j WHERE j.topic_id = n.topic_id AND j.status = 'PROCESSING')
  AND NOT EXISTS (SELECT 1 FROM topic_sources s JOIN generation_sources g ON g.source_id = s.id WHERE s.topic_id = n.topic_id);

DO $$
DECLARE c int;
BEGIN
  SELECT count(*) INTO c FROM target_topics;
  IF c <> 64 THEN RAISE EXCEPTION 'expected 64 target topics, got %', c; END IF;
END $$;

DELETE FROM topic_sources s USING target_topics x WHERE s.topic_id = x.topic_id;
INSERT INTO topic_sources(id, topic_id, url)
SELECT gen_random_uuid(), n.topic_id, n.url FROM new_sources n JOIN target_topics x USING (topic_id);

-- 확인: 대상 토픽의 출처가 new_sources와 정확히 일치해야 함
DO $$
DECLARE d int;
BEGIN
  SELECT count(*) INTO d FROM (
    (SELECT topic_id, url FROM topic_sources WHERE topic_id IN (SELECT topic_id FROM target_topics)
     EXCEPT SELECT topic_id, url FROM new_sources)
    UNION ALL
    (SELECT topic_id, url FROM new_sources EXCEPT SELECT topic_id, url FROM topic_sources)) diff;
  IF d <> 0 THEN RAISE EXCEPTION 'source mismatch after update: %', d; END IF;
END $$;

SELECT count(*) AS topics_updated FROM target_topics;
SELECT count(*) AS total_topic_sources FROM topic_sources;
COMMIT;
